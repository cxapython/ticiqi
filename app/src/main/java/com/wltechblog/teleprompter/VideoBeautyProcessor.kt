// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix as ImageMatrix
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
    private val onFaceOutline: (VideoBeautyProcessor, FloatArray?) -> Unit = { _, _ -> }
) : SurfaceProcessor, Closeable {
    private val thread = HandlerThread("TeleprompterBeauty").apply { start() }
    private val handler = Handler(thread.looper)
    private val callbacks = Executor { if (!handler.post(it)) throw RejectedExecutionException() }
    private val closing = AtomicBoolean()
    private val renderer = OpenGlRenderer()
    private val sourceMatrix = FloatArray(16)
    private val targetMatrix = FloatArray(16)
    enum class FaceStatus { SEARCHING, FOUND, LANDMARKS_UNSTABLE, MISSING, UNAVAILABLE }

    private data class Scene(val beauty: BeautySettings, val editing: Boolean = false, val outline: Boolean = false) {
        val tracking get() = editing || beauty.reshapes
    }

    @Volatile private var scene = Scene(settings)
    private val tracker = FaceTracker(context, { onTrackingError(this, it) })
    private var lastFaceStatus: FaceStatus? = null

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
                    renderer.init(DynamicRange.SDR, object : ShaderProvider {
                        override fun createFragmentShader(sampler: String, coord: String) =
                            VideoBeauty.fragmentShader(0, sampler, coord, size.width, size.height, reshape = true, adjustableSkin = true)
                    })
                    initialized = true
                    warp = FaceWarp()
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

    private fun render(texture: SurfaceTexture) {
        if (source !== texture || closing.get() || failed) return
        try {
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
            updateWarp(now, current)
            for ((output, surface) in outputs) {
                output.updateTransformMatrix(targetMatrix, sourceMatrix)
                renderer.render(timestamp, targetMatrix, surface)
            }
            if (!ready && outputs.isNotEmpty() && timestamp > 0L) {
                ready = true
                onReady(this)
            }
            if (timestamp > 0L && outputs.isNotEmpty() && current.tracking) sampleForTracking(now, current)
        } catch (error: RuntimeException) {
            fail(error)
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

    private fun updateWarp(now: Long, current: Scene) {
        val effect = warp ?: return
        val latest = tracker.latest?.takeIf { current.tracking && it.generation == generation }
        val age = latest?.let { now - it.timeMs } ?: Long.MAX_VALUE
        val target = latest?.geometry?.takeIf { age <= TRACKING_EXPIRY_MS }
        val dt = (now - lastFrameMs).coerceIn(1L, 100L).toFloat()
        lastFrameMs = now
        val blend = 1f - exp(-dt / 44f)
        if (target != null) geometry = geometry?.smoothTo(target, blend) ?: target
        gain += ((if (target != null) 1f else 0f) - gain) * blend
        if (gain < 0.01f && target == null) geometry = null
        effect.apply(geometry, current.beauty, gain)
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
        if ((lastSampleMs != Long.MIN_VALUE && now - lastSampleMs < SAMPLE_INTERVAL_MS) || !work.wantsFrame()) return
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
        val shortSide = minOf(frameSize.width, frameSize.height).toFloat()
        work.submit(image, uv, frameSize.width / shortSide, frameSize.height / shortSide, now, generation,
            foreheadEnabled = current.beauty.forehead > 0, outlineEnabled = current.outline)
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
        if (closing.compareAndSet(false, true)) handler.post {
            tracker.close()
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
        const val TRACKING_EXPIRY_MS = 320L
        const val OUTLINE_EXPIRY_MS = 450L
    }
}
