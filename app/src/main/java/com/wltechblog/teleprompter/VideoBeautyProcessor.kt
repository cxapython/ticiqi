// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix as ImageMatrix
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.DynamicRange
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.processing.OpenGlRenderer
import androidx.camera.core.processing.ShaderProvider
import com.wltechblog.teleprompter.mtlab.MtRealtimeEngine
import com.wltechblog.teleprompter.mtlab.MtRtPassthrough
import java.io.Closeable
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.roundToInt

/** Applies the same GPU effect to the Preview and Recorder surfaces, never to the prompt UI. */
// OpenGlRenderer and ShaderProvider are AndroidX internals. The project pins CameraX 1.3.4;
// re-run preview/audio/video tests when updating it. The surface/lifecycle contract is public.
@SuppressLint("RestrictedApi")
internal class VideoBeautyProcessor(
    context: Context,
    settings: BeautySettings,
    private val onReady: (VideoBeautyProcessor) -> Unit,
    private val onError: (VideoBeautyProcessor, Throwable) -> Unit,
    private val onTrackingError: (VideoBeautyProcessor, Throwable) -> Unit,
    private val onFaceStatus: (VideoBeautyProcessor, FaceStatus) -> Unit = { _, _ -> },
    private val onFaceOutline: (VideoBeautyProcessor, FloatArray?) -> Unit = { _, _ -> },
    private val onMtError: (VideoBeautyProcessor, Throwable) -> Unit = { _, _ -> },
    mtEnabled: Boolean = false,
    private val mtRtPassthrough: Boolean = false,
    private val locateCheeks: (FaceGeometry?) -> CheekRegion? = CheekRegion.Companion::from
) : SurfaceProcessor, Closeable {
    // libmtrteffectcore requires a GL thread whose name contains "GLThread".
    private val thread = HandlerThread("GLThread-TeleprompterBeauty").apply { start() }
    private val handler = Handler(thread.looper)
    private val callbacks = Executor { if (!handler.post(it)) throw RejectedExecutionException() }
    private val closing = AtomicBoolean()
    private val renderer = OpenGlRenderer()
    private val sourceMatrix = FloatArray(16)
    private val targetMatrix = FloatArray(16)
    enum class FaceStatus { SEARCHING, FOUND, LANDMARKS_UNSTABLE, MISSING, UNAVAILABLE }

    private data class Scene(val beauty: BeautySettings, val editing: Boolean = false, val outline: Boolean = false) {
        val tracking get() = editing || beauty.reshapes || (beauty.classicWhitening && beauty.brighten > 0)
    }

    @Volatile private var scene = Scene(settings)
    private val tracker = FaceTracker(context, { onTrackingError(this, it) })
    private val appContext = context.applicationContext
    @Volatile private var mtEnabled = mtEnabled
    private var mtEngine: MtRealtimeEngine? = null // Created/closed on the GL thread.
    private var mtMaskGl: MtSkinMask? = null // GL thread only.
    private var mtRt: MtRtPassthrough? = null // GL thread only (M3a passthrough).
    private var mtClaimed: android.graphics.Bitmap? = null // GL thread; recycled when superseded.
    private var lastFaceStatus: FaceStatus? = null

    fun setMtEnabled(enabled: Boolean) {
        mtEnabled = enabled
        if (enabled) handler.post {
            if (mtEngine == null && !closing.get() && !failed) {
                mtEngine = MtRealtimeEngine(appContext) { onMtError(this@VideoBeautyProcessor, it) }
            }
        }
    }

    fun updateSettings(beauty: BeautySettings, editing: Boolean = false, showOutline: Boolean = false) {
        scene = Scene(beauty, editing, editing && showOutline)
    }
    private val outputs = LinkedHashMap<SurfaceOutput, Surface>()
    // Only the GL thread owns the following state.
    private var initialized = false
    private var source: SurfaceTexture? = null
    private var inputCount = 0
    private var ready = false
    private var failed = false
    private var warp: FaceWarp? = null
    private var frameSize = Size(1, 1)
    private var trackingTransform: CameraTextureTransform? = null
    private var transformLogged = false
    private var detectionSize = Size(1, 1)
    private var bufferToSensor: ImageMatrix? = null
    private var outlineVisible = false
    private var smoothedOutline: List<FacePoint>? = null
    private var rotation = -1
    private var generation = 0
    private var lastSampleMs = Long.MIN_VALUE
    private var lastFrameMs = 0L
    private var geometry: FaceGeometry? = null
    private var gain = 0f

    val effect: CameraEffect = object : CameraEffect(
        PREVIEW or VIDEO_CAPTURE, Executor { it.run() }, this@VideoBeautyProcessor,
        { onError(this@VideoBeautyProcessor, it) }
    ) {}

    override fun onInputSurface(request: SurfaceRequest) {
        dispatch({ request.willNotProvideSurface() }) {
            var texture: SurfaceTexture? = null
            var surface: Surface? = null
            try {
                if (!initialized) {
                    val size = request.resolution
                    var cameraSampler: String? = null
                    renderer.init(DynamicRange.SDR, object : ShaderProvider {
                        override fun createFragmentShader(sampler: String, coord: String): String {
                            cameraSampler = sampler
                            return VideoBeauty.fragmentShader(0, sampler, coord, size.width, size.height,
                                reshape = true, adjustableSkin = true, mtMask = true,
                                mtRtSource = mtRtPassthrough)
                        }
                    })
                    initialized = true
                    warp = FaceWarp()
                    if (!mtRtPassthrough) mtMaskGl = MtSkinMask(checkNotNull(cameraSampler))
                    if (mtRtPassthrough && mtRt == null) {
                        // GL thread, same moment as MtSkinMask: the CameraX program
                        // is current, so uMtTex can be pinned inside init().
                        MtRtPassthrough().also {
                            it.init(appContext, size.width, size.height)
                            mtRt = it
                        }
                    }
                    if ((mtEnabled || mtRtPassthrough) && mtEngine == null) {
                        mtEngine = MtRealtimeEngine(appContext) { onMtError(this@VideoBeautyProcessor, it) }
                    }
                    outputs.values.forEach(renderer::registerOutputSurface)
                }
                val cameraTexture = SurfaceTexture(renderer.textureName).also { texture = it }
                cameraTexture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
                val cameraSurface = Surface(cameraTexture).also { surface = it }
                cameraTexture.setOnFrameAvailableListener(::render, handler)
                frameSize = request.resolution
                rotation = -1
                bufferToSensor = null
                trackingTransform = null
                transformLogged = false
                resetTracking()
                request.setTransformationInfoListener(callbacks) { info ->
                    if (source !== cameraTexture) return@setTransformationInfoListener
                    bufferToSensor = ImageMatrix().takeIf { info.sensorToBufferTransform.invert(it) }
                    if (rotation != info.rotationDegrees || trackingTransform == null) {
                        rotation = info.rotationDegrees
                        val camera = request.camera.takeIf { info.hasCameraTransform() }
                        val orientation = camera?.cameraInfo?.sensorRotationDegrees
                        val mirrored = camera?.isFrontFacing == true
                        trackingTransform = CameraTextureTransform(orientation, mirrored)
                        transformLogged = false
                        Log.d(TAG, "Tracking rotation=$rotation, sensor=$orientation, front=$mirrored, input=$frameSize")
                        val width = frameSize.width
                        val height = frameSize.height
                        val factor = 224f / minOf(width, height)
                        val w = (width * factor).roundToInt()
                        val h = (height * factor).roundToInt()
                        detectionSize = if (rotation % 180 == 0) Size(w, h) else Size(h, w)
                        resetTracking()
                    }
                }
                request.provideSurface(cameraSurface, callbacks) {
                    request.clearTransformationInfoListener()
                    if (source === cameraTexture) source = null
                    cameraTexture.setOnFrameAvailableListener(null)
                    cameraTexture.release()
                    cameraSurface.release()
                    inputCount--
                    maybeRelease()
                }
                inputCount++
                source = cameraTexture
            } catch (error: RuntimeException) {
                request.willNotProvideSurface()
                texture?.release()
                surface?.release()
                if (mtRtPassthrough) {
                    MtRtPassthrough.lastError = "input: ${error.javaClass.simpleName}: ${error.message}"
                }
                fail(error)
            }
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        dispatch(output::close) {
            try {
                val surface = output.getSurface(callbacks) {
                    outputs.remove(output)?.let { if (initialized) renderer.unregisterOutputSurface(it) }
                    output.close()
                }
                if (initialized) renderer.registerOutputSurface(surface)
                outputs[output] = surface
            } catch (error: RuntimeException) {
                output.close()
                fail(error)
            }
        }
    }

    val isM3Preview get() = mtRtPassthrough
    private var pairMaskTimeMs = -1L

    private fun render(texture: SurfaceTexture) {
        if (source !== texture || closing.get() || failed) return
        try {
            // Consume requests before latching, not after publishing a surface: a request
            // made while the previous frame is finishing belongs to the next input.
            val pairTarget = if (PreviewPair.ENABLED && mtRtPassthrough && PreviewPair.take(this))
                outputs.keys.firstOrNull { it.targets and CameraEffect.PREVIEW != 0 } else null
            texture.updateTexImage()
            texture.getTransformMatrix(sourceMatrix)
            trackingTransform?.let {
                it.update(sourceMatrix)
                if (!transformLogged) {
                    transformLogged = true
                    Log.d(TAG, "Tracking texture axes=${sourceMatrix[0]},${sourceMatrix[1]},${sourceMatrix[4]},${sourceMatrix[5]}")
                }
            }
            val timestamp = texture.timestamp
            val now = SystemClock.uptimeMillis()
            val current = scene
            if (PreviewPair.ENABLED && mtRtPassthrough && LiveAb.begin(this, timestamp, frameSize, current.beauty)) {
                resetTracking() // Reject pre-switch results, including an in-flight worker completion.
                lastFacesResult = null
                LiveAb.pendingFace(-1L)
                mtRt?.updateFaces(MtRtPassthrough.FacePacket(0, frameSize.width, frameSize.height,
                    emptyArray(), emptyArray(), floatArrayOf(), floatArrayOf(), floatArrayOf(), intArrayOf()))
            }
            val region = updateWarp(now, current)
            updateMtMask(now, current)
            logRenderFps(now)
            mtRt?.let { pass ->
                pass.updateBeauty(current.beauty, region)
                // M3b: push the newest MT detection (buffer-percent coords) into the
                // passthrough chain before rendering; it injects MTRtEffectFaceData
                // only when the detection result changed.
                if (!PreviewPair.ENABLED || !LiveAb.mute()) updateMtFaces(pass)
                // M3a: OES -> engine (empty filter) -> uMtTex; then restore the
                // default FBO for the CameraX window-surface draws.
                pass.renderFrame(renderer.textureName)
                if (MtRtPassthrough.degraded) {
                    if (PreviewPair.ENABLED) LiveAb.finish()
                    fail(RuntimeException("MTRtEffectRender passthrough GL failure"))
                    return
                }
                pass.bindForOutput(renderer.textureName)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            }
            mtMaskGl?.bindNormalFrame(renderer.textureName)
            for ((output, surface) in outputs) {
                output.updateTransformMatrix(targetMatrix, sourceMatrix)
                if (mtRtPassthrough) {
                    // Stage A sets the viewport to the input size. CameraX 1.3.4 skips
                    // viewport/scissor setup when reusing its current output Surface.
                    // Cover this target, including portions a prior buffer may still hold.
                    val size = output.size
                    GLES20.glViewport(0, 0, size.width, size.height)
                }
                renderer.render(timestamp, targetMatrix, surface)
                if (PreviewPair.ENABLED && mtRtPassthrough && output.targets and CameraEffect.PREVIEW != 0)
                    LiveAb.preview(timestamp, output.size, generation, pairMaskTimeMs)
                if (PreviewPair.ENABLED && output === pairTarget && timestamp > 0) {
                    val faceAge = lastFacesResult?.let { now - it.timeMs }
                    val maskAge = pairMaskTimeMs.takeIf { it >= 0 }?.let { now - it }
                    PreviewPair.capture(appContext, renderer, requireNotNull(warp), output.size, targetMatrix,
                        "timestampNs=$timestamp\nroute=M3\nsize=${output.size}\nsettings=${current.beauty}\n" +
                        "observedFaceResultAgeMs=$faceAge\nselectedMaskAgeMs=$maskAge\nuv=${targetMatrix.joinToString()}\n")
                }
            }
            if (!ready && outputs.isNotEmpty() && timestamp > 0L) {
                ready = true
                onReady(this)
            }
            if (timestamp > 0L && outputs.isNotEmpty() && (current.tracking || mtEnabled || mtRtPassthrough)) {
                if (!PreviewPair.ENABLED || !LiveAb.mute()) sampleForTracking(now, current)
            }
            if (PreviewPair.ENABLED) LiveAb.finish()
        } catch (error: RuntimeException) {
            if (PreviewPair.ENABLED) LiveAb.finish()
            if (mtRtPassthrough) {
                MtRtPassthrough.lastError = "render: ${error.javaClass.simpleName}: ${error.message}"
            }
            fail(error)
        }
    }

    /** Keep ownership until a newer bitmap arrives; an expired mask is not sampled. */
    private fun updateMtMask(now: Long, current: Scene) {
        val engine = mtEngine
        val active = (mtEnabled || mtRtPassthrough) && engine != null && !engine.unavailable
        val result = if (active && (!PreviewPair.ENABLED || !LiveAb.skipMask())) engine?.claimLatest() else null
        if (result != null && result.mask !== mtClaimed) {
            mtClaimed?.recycle()
            mtClaimed = result.mask
        }
        val mask = result?.mask?.takeIf {
            result.generation == generation && now - result.maskTimeMs <= MT_MASK_EXPIRY_MS &&
                isSkinMaskAligned(result.maskFacePose, result.facePose) &&
                (current.beauty.skin > 0 || current.beauty.brighten > 0 || current.beauty.ruddy > 0) &&
                (!PreviewPair.ENABLED || LiveAb.sampleEligible(now, result.maskTimeMs, result.generation))
        }
        if (PreviewPair.ENABLED) pairMaskTimeMs = if (mask == null) -1L else result.maskTimeMs
        mtMaskGl?.apply(mask, result?.maskUv ?: IDENTITY_UV, enable = mask != null, matchSource = result?.maskHasSource == true)
        mtRt?.updateSkinMask(mask, result?.maskUv, matchSource = result?.maskHasSource == true)
    }

    // M3b face bridge state (GL thread): last detection result already forwarded.
    private var lastFacesResult: MtRealtimeEngine.Result? = null

    /**
     * M3b: reads the newest MT detection and hands it to the passthrough chain in
     * the engine's percent-coordinate layout. The detector (snoopy/MTAiEngine)
     * reports bounds/points ALREADY NORMALIZED to [0,1] of the submitted
     * snapshot (verified on-device: 224x224 probe -> bounds (0.33,0.31)-(0.68,
     * 0.66)); the upright snapshot UVs are mapped back into raw camera buffer
     * pixels through the GL-owned tracking transform, then normalized by the
     * frame size; detectSize is the frame size. Dividing by snapW/snapH here
     * used to shrink the face rect to a ~1px dot, killing every face-gated
     * Anatta channel (verified with MtRtChannelQuantifyTest).
     */
    private fun updateMtFaces(pass: MtRtPassthrough) {
        val engine = mtEngine ?: return
        val result = engine.latest?.takeIf { it.generation == generation }
        if (result === lastFacesResult) return
        lastFacesResult = result
        val transform = trackingTransform
        if (result == null || transform == null) return // Keep the last injected data.
        val width = frameSize.width
        val height = frameSize.height
        val count = result.faces.size
        val rects = Array(count) { RectF() }
        val landmarks = Array(count) { emptyArray<PointF>() }
        val yaw = FloatArray(count)
        val pitch = FloatArray(count)
        val roll = FloatArray(count)
        val ids = IntArray(count)
        for ((i, face) in result.faces.withIndex()) {
            val coords = FloatArray(face.points.size * 2)
            for ((j, point) in face.points.withIndex()) {
                // Detector coords are already snapshot-normalized UVs.
                coords[2 * j] = point.x
                coords[2 * j + 1] = point.y
            }
            if (!transform.mapToBuffer(coords, width, height)) return
            val points = Array(face.points.size) { j ->
                PointF(coords[2 * j] / width, coords[2 * j + 1] / height)
            }
            // Rect corners ride the same transform; re-normalize to a bounds rect.
            val corners = floatArrayOf(
                face.bounds.left, face.bounds.top,
                face.bounds.right, face.bounds.bottom,
            )
            if (!transform.mapToBuffer(corners, width, height)) return
            rects[i] = RectF(
                minOf(corners[0], corners[2]) / width,
                minOf(corners[1], corners[3]) / height,
                maxOf(corners[0], corners[2]) / width,
                maxOf(corners[1], corners[3]) / height,
            )
            landmarks[i] = points
            yaw[i] = face.yaw
            pitch[i] = face.pitch
            roll[i] = face.roll
            ids[i] = face.id
        }
        pass.updateFaces(MtRtPassthrough.FacePacket(
            count, width, height, rects, landmarks, yaw, pitch, roll, ids))
        if (PreviewPair.ENABLED) LiveAb.pendingFace(result.timeMs)
    }

    private var renderFrames = 0
    private var renderFpsStart = 0L

    private fun logRenderFps(now: Long) {
        renderFrames++
        if (renderFpsStart == 0L) renderFpsStart = now
        val elapsed = now - renderFpsStart
        if (elapsed >= 2000L) {
            Log.i(TAG, ("MtRt render fps=%.1f frames=%d mt=$mtEnabled mtrt=$mtRtPassthrough " +
                "faces=${MtRtPassthrough.lastFaceCount} injects=${MtRtPassthrough.faceInjects}").format(
                renderFrames * 1000.0 / elapsed, renderFrames))
            renderFpsStart = now
            renderFrames = 0
        }
    }

    private fun resetTracking() {
        generation++
        lastSampleMs = Long.MIN_VALUE
        lastFrameMs = 0
        geometry = null
        smoothedOutline = null
        gain = 0f
    }

    private fun updateWarp(now: Long, current: Scene): CheekRegion? {
        val effect = warp ?: return null
        val latest = tracker.latest?.takeIf { current.tracking && it.generation == generation }
        val age = latest?.let { now - it.timeMs } ?: Long.MAX_VALUE
        val target = latest?.geometry?.takeIf { age <= TRACKING_EXPIRY_MS }
        val dt = (now - lastFrameMs).coerceIn(1L, 100L).toFloat()
        lastFrameMs = now
        val blend = 1f - exp(-dt / 44f)
        if (target != null) geometry = geometry?.smoothTo(target, blend) ?: target
        gain += ((if (target != null) 1f else 0f) - gain) * blend
        if (gain < 0.01f && target == null) geometry = null
        // Tone must not borrow the reshape fade-out on a cut, lost face or old observation.
        val region = if (current.beauty.classicWhitening && current.beauty.brighten > 0)
            locateCheeks(target?.takeIf { age in 0L..TONE_EXPIRY_MS }) else null
        effect.tone.apply(current.beauty.classicWhitening, region)
        effect.apply(geometry, current.beauty, gain)
        if (PreviewPair.ENABLED) LiveAb.warp(geometry != null && gain > 0.001f && current.beauty.reshapes)
        val status = if (!current.editing) null else when {
            tracker.unavailable -> FaceStatus.UNAVAILABLE
            target != null -> FaceStatus.FOUND
            latest == null -> FaceStatus.SEARCHING
            latest.found && age <= OUTLINE_EXPIRY_MS -> FaceStatus.LANDMARKS_UNSTABLE
            else -> FaceStatus.MISSING
        }
        if (lastFaceStatus != status) {
            lastFaceStatus = status
            status?.let {
                Log.d(TAG, "Tracking status=$it")
                onFaceStatus(this, it)
            }
        }
        val path = if (current.outline && (status == FaceStatus.FOUND || status == FaceStatus.LANDMARKS_UNSTABLE)) {
            latest?.outline?.takeIf { it.isNotEmpty() }
        } else null
        val previous = smoothedOutline
        smoothedOutline = if (path != null && previous != null && previous.size == path.size &&
            (previous.first() - path.first()).length() < 0.08f) {
            path.mapIndexed { i, point -> previous[i].mix(point, blend) }
        } else path
        val sensorOutline = smoothedOutline?.let(::outlineInSensorCoordinates)
        if (sensorOutline != null || outlineVisible) onFaceOutline(this, sensorOutline)
        outlineVisible = sensorOutline != null
        return region
    }

    /** CameraX shares a single effect output with Recorder, so the guide must stay in UI. */
    private fun outlineInSensorCoordinates(points: List<FacePoint>): FloatArray? {
        val toSensor = bufferToSensor ?: return null
        val transform = trackingTransform ?: return null
        val width = frameSize.width
        val height = frameSize.height
        val shortSide = minOf(width, height).toFloat()
        val coordinates = FloatArray(points.size * 2)
        for ((i, p) in points.withIndex()) {
            coordinates[2 * i] = p.x * shortSide / width
            coordinates[2 * i + 1] = p.y * shortSide / height
        }
        if (!transform.mapToBuffer(coordinates, width, height)) return null
        toSensor.mapPoints(coordinates)
        return coordinates
    }

    private fun sampleForTracking(now: Long, current: Scene) {
        val work = tracker
        val effect = warp ?: return
        val transform = trackingTransform ?: return
        if (lastSampleMs != Long.MIN_VALUE && now - lastSampleMs < SAMPLE_INTERVAL_MS) return
        val mt = mtEngine?.takeIf { mtEnabled || mtRtPassthrough }
        val trackIt = current.tracking && work.wantsFrame()
        val mtIt = mt != null && mt.wantsFrame()
        if (!trackIt && !mtIt) return
        lastSampleMs = now
        val uv = transform.upright(rotation)
        val image = try {
            effect.rawFrame(true)
            renderer.snapshot(detectionSize, uv)
        } catch (error: RuntimeException) {
            // A readback failure should not stop a recording or leave the intermediate FBO bound.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            work.fail(error)
            return
        } finally {
            effect.rawFrame(false)
        }
        // MT consumes a copy in parallel with the MediaPipe tracker; each recycles its own.
        if (mtIt) mt!!.submit(
            image.copy(image.config ?: android.graphics.Bitmap.Config.ARGB_8888, false),
            uv.copyOf(), now, generation)
        if (trackIt) {
            val shortSide = minOf(frameSize.width, frameSize.height).toFloat()
            work.submit(image, uv, frameSize.width / shortSide, frameSize.height / shortSide, now, generation,
                foreheadEnabled = current.beauty.forehead > 0, outlineEnabled = current.outline)
        } else {
            image.recycle()
        }
    }

    private fun fail(error: Throwable) {
        if (failed || closing.get()) return
        failed = true
        onError(this, error)
    }

    private fun dispatch(abort: () -> Unit, action: () -> Unit) {
        if (closing.get() || !handler.post { if (closing.get() || failed) abort() else action() }) abort()
    }

    override fun close() {
        if (PreviewPair.ENABLED) LiveAb.detach(this)
        if (closing.compareAndSet(false, true)) handler.post {
            tracker.close()
            mtClaimed?.recycle()
            mtClaimed = null
            mtRt?.release()
            mtRt = null
            mtMaskGl?.release()
            mtMaskGl = null
            mtEngine?.close()
            mtEngine = null
            maybeRelease()
        }
    }

    private fun maybeRelease() {
        // CameraX still owns each provided surface until its completion callback arrives.
        if (!closing.get() || inputCount != 0) return
        try {
            if (initialized) renderer.release()
        } finally {
            initialized = false
            outputs.keys.forEach(SurfaceOutput::close)
            outputs.clear()
            thread.quitSafely()
        }
    }

    private companion object {
        const val TAG = "TeleprompterBeauty"
        const val SAMPLE_INTERVAL_MS = 100L
        const val TONE_EXPIRY_MS = 160L
        const val TRACKING_EXPIRY_MS = 320L
        const val OUTLINE_EXPIRY_MS = 450L
        const val MT_MASK_EXPIRY_MS = 900L
        val IDENTITY_UV = FloatArray(16).apply {
            this[0] = 1f; this[5] = 1f; this[10] = 1f; this[15] = 1f
        }
    }
}
