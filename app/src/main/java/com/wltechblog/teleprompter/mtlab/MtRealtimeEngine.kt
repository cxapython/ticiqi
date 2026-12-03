// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter.mtlab

import com.wltechblog.teleprompter.LiveAb
import com.wltechblog.teleprompter.PreviewPair
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import com.meitu.mtlab.MTAiInterface.MTAiEngineMode
import com.meitu.mtlab.MTAiInterface.MTFaceModule.MTFaceOption
import com.meitu.mtlab.MTAiInterface.MTSegmentModule.MTSegmentOption
import com.meitu.mtlab.MTAiInterface.MeituAiEngine
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineEnableOption
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineFrame
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineImage
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineType
import com.wltechblog.teleprompter.SkinMaskMotion
import com.wltechblog.teleprompter.SkinMaskFace
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * M2b realtime MT engine: consumes small GL snapshots from the CameraX effect and
 * publishes an MT skin mask for the beauty shader's region gate. Single in-flight
 * inference; frames are dropped when busy, never queued.
 *
 * M2b-1 measured on RMX3350 (1280x720 RGBA, 100 frames, budget 41ms):
 *   face detect 14.80ms PASS, segment SKIN 52.71ms OVER -> interval x4 = 6.06ms PASS.
 * VIDEOSKIN register fails (rc=-1) on this build in both modes, so SKIN runs every
 * [SKIN_INTERVAL] submits; face-only submits keep the mask alive in between.
 */
internal class MtRealtimeEngine(context: Context, private val onError: (Throwable) -> Unit) : Closeable {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "MtRealtime") }
    private val busy = AtomicBoolean()
    private val closed = AtomicBoolean()
    private var engine: MeituAiEngine? = null // Owned exclusively by the worker.
    private var faceOptions: MTAiEngineEnableOption? = null
    private var fullOptions: MTAiEngineEnableOption? = null
    @Volatile private var failed = false
    val unavailable get() = failed
    @Volatile var latest: Result? = null
        private set
    // GL-consumer ownership: the processor claims a mask, uploads it, and recycles it
    // when superseded. The worker recycles unclaimed masks when it overwrites latest.
    private var claimedMask: Bitmap? = null
    private val maskLock = Any()

    /** Called from the render thread: marks the current mask as consumer-owned. */
    fun claimLatest(): Result? = synchronized(maskLock) {
        val current = latest ?: return null
        claimedMask = current.mask
        current
    }

    private var submitCount = 0L
    private var maskCount = 0L
    private var foundCount = 0L
    private var fpsWindowStart = 0L

    /** One detected face, coordinates normalized to [0,1] of the submitted snapshot. */
    class Face(
        val id: Int,
        val bounds: RectF,
        /** MTFace 132 landmarks, snapshot-normalized [0,1] (verified on-device). */
        val points: Array<PointF>,
        val yaw: Float, val pitch: Float, val roll: Float,
    ) {
        fun maskPose() = SkinMaskFace(bounds.left, bounds.top, bounds.right, bounds.bottom,
            FloatArray(points.size * 2) { i ->
                val point = points[i / 2]
                if (i % 2 == 0) point.x else point.y
            })
    }

    class Result(
        val generation: Int, val timeMs: Long,
        /** Skin mask (R), optionally with source evidence (GB); may be reused from an earlier segmentation snapshot. */
        val mask: Bitmap?,
        /** Affine mapping mask bitmap normalized coords to camera texture UVs. */
        val uv: FloatArray,
        /** Faces from this submit's detection run (empty when none were found). */
        val faces: List<Face> = emptyList(),
        val snapshotWidth: Int = 0,
        val snapshotHeight: Int = 0,
        /** Metadata belongs to the mask's capture, not the latest face-only result. */
        val maskTimeMs: Long = timeMs,
        val maskUv: FloatArray = uv,
        val facePose: SkinMaskFace? = faces.firstOrNull()?.maskPose(),
        val maskFacePose: SkinMaskFace? = facePose,
        val maskHasSource: Boolean = false,
    )

    // Called only from the render thread, like close().
    fun wantsFrame() = !failed && !closed.get() && !busy.get()

    fun submit(image: Bitmap, uv: FloatArray, timeMs: Long, generation: Int) {
        if (closed.get() || failed || !busy.compareAndSet(false, true)) {
            image.recycle()
            return
        }
        if (PreviewPair.ENABLED) LiveAb.aiQueued(this,timeMs,uv)
        executor.execute {
            try {
                if (!closed.get()) {
                    dumpDir?.let { dir ->
                        if (dumpDone.compareAndSet(false, true)) {
                            dir.mkdirs()
                            java.io.File(dir, "last_frame.jpg").outputStream().use {
                                image.compress(Bitmap.CompressFormat.JPEG, 90, it)
                            }
                            Log.i(TAG, "snapshot dumped to ${dir.absolutePath}/last_frame.jpg")
                        }
                    }
                    val existing = engine ?: run {
                        val created = create(image.width, image.height)
                        engine = created.first
                        faceOptions = created.second
                        fullOptions = created.third
                        created.first
                    }
                    submitCount++
                    val runSkin = (submitCount - 1) % SKIN_INTERVAL == 0L &&
                        (!PreviewPair.ENABLED || !LiveAb.skipJobMask(this))
                    val options = if (runSkin) fullOptions else faceOptions
                    val mtImage = MTAiEngineImage.createImageFromBitmap(image)
                    if (mtImage != null) {
                        try {
                            val frame = MTAiEngineFrame().apply {
                                colorImage = mtImage
                                firstFrame = false
                            }
                            if (PreviewPair.ENABLED) LiveAb.aiStart(this, options === fullOptions)
                            val runResult = existing.run(frame, options)
                            if (PreviewPair.ENABLED) LiveAb.aiEnd(this)
                            val faces = runResult?.faceResult?.faces.orEmpty().map { face ->
                                Face(
                                    id = face.ID,
                                    bounds = face.faceBounds ?: RectF(),
                                    points = face.facePoints ?: emptyArray(),
                                    yaw = face.yawAngle, pitch = face.pitchAngle, roll = face.rollAngle,
                                )
                            }
                            val found = faces.isNotEmpty()
                            if (found) foundCount++
                            detects++
                            if (found) detectsWithFaces++
                            // M3b: publish on every submit so the face bridge sees each
                            // detection result; the previous mask survives face-only submits.
                            val matchSource = runSkin && (!PreviewPair.ENABLED || LiveAb.matchMaskJob(this))
                            val mask = if (runSkin) {
                                val segment = runResult?.segmentResult?.skinSegment
                                if (segment?.maskData != null) {
                                    maskCount++
                                    if (matchSource) {
                                        val start = if (PreviewPair.ENABLED) System.nanoTime() else 0L
                                        SkinMaskMotion.pack(image, segment.maskData, segment.width, segment.height, segment.stride).also {
                                            if (PreviewPair.ENABLED) LiveAb.packed(this, System.nanoTime() - start)
                                        }
                                    } else toGrayBitmap(segment.maskData, segment.width, segment.height, segment.stride)
                                } else null
                            } else null
                            if (PreviewPair.ENABLED && mask != null) LiveAb.built(this,mask)
                            publish(Result(generation, timeMs, mask, uv, faces, image.width, image.height,
                                maskHasSource = mask != null && matchSource),
                                reuseMask = !runSkin)
                            logFps(timeMs, found)
                        } finally {
                            mtImage.release()
                        }
                    }
                }
            } catch (error: RuntimeException) {
                fail(error)
            } catch (error: LinkageError) {
                fail(error)
            } finally {
                if (PreviewPair.ENABLED) LiveAb.aiDone(this)
                image.recycle()
                busy.set(false)
            }
        }
    }

    private fun create(width: Int, height: Int): Triple<MeituAiEngine, MTAiEngineEnableOption, MTAiEngineEnableOption> {
        for (lib in listOf("c++_shared", "fftw3", "yuv", "Manis", "MTAiInterface")) {
            System.loadLibrary(lib)
        }
        val engine = MeituAiEngine(appContext, MTAiEngineMode.IMAGE)
        val faceOptions = MTAiEngineEnableOption()
        faceOptions.faceOption.apply {
            option = MTFaceOption.MT_FACE_ENABLE_FACE
            maxFaceNum = 1
            asyncFd = false
        }
        val faceRc = engine.registerModule(MTAiEngineType.FACE_MODULE, faceOptions.faceOption, appContext.assets)
        Log.i(TAG, "face.register rc=$faceRc")
        if (faceRc != 0) {
            engine.release()
            throw IllegalStateException("MT face module unavailable: $faceRc")
        }
        // SKIN registers and runs on every SKIN_INTERVAL-th submit only.
        val fullOptions = MTAiEngineEnableOption()
        fullOptions.faceOption.apply {
            option = MTFaceOption.MT_FACE_ENABLE_FACE
            maxFaceNum = 1
            asyncFd = false
        }
        fullOptions.segmentOption.apply {
            option = MTSegmentOption.MT_SEGMENT_ENABLE_SKIN or
                MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
            rtNeedCpuData = true
            maskWidth = width
            maskHeight = height
        }
        val segmentRc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, fullOptions.segmentOption, appContext.assets)
        Log.i(TAG, "segment.register rc=$segmentRc mask=${width}x$height")
        if (segmentRc != 0) {
            engine.unregisterModule(MTAiEngineType.FACE_MODULE)
            engine.release()
            throw IllegalStateException("MT skin module unavailable: $segmentRc")
        }
        return Triple(engine, faceOptions, fullOptions)
    }

    private fun toGrayBitmap(data: ByteArray, width: Int, height: Int, stride: Int): Bitmap {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val row = y * stride
            val out = y * width
            for (x in 0 until width) {
                val gray = data[row + x].toInt() and 0xff
                pixels[out + x] = gray or (gray shl 8) or (gray shl 16) or (gray shl 24)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** Swap in the newest result; a null-mask submit keeps the previous live mask. */
    private fun publish(result: Result, reuseMask: Boolean) = synchronized(maskLock) {
        val previous = latest
        val merged = if (reuseMask && previous?.mask != null && previous.generation == result.generation) {
            Result(result.generation, result.timeMs, previous.mask, result.uv,
                result.faces, result.snapshotWidth, result.snapshotHeight,
                previous.maskTimeMs, previous.maskUv, result.facePose, previous.maskFacePose, previous.maskHasSource)
        } else result
        latest = merged
        if (previous?.mask != null && previous.mask !== claimedMask && previous.mask !== merged.mask) {
            previous.mask.recycle()
        }
    }

    private fun logFps(timeMs: Long, found: Boolean) {
        if (fpsWindowStart == 0L) fpsWindowStart = timeMs
        val elapsed = timeMs - fpsWindowStart
        if (elapsed >= 2000L) {
            Log.i(TAG, ("MtRt detect fps=%.1f submits=%d masks=%d facesFound=%d/%d face=%b").format(
                submitCount * 1000.0 / elapsed, submitCount, maskCount, foundCount, submitCount, found))
            fpsWindowStart = timeMs
            submitCount = 0
            maskCount = 0
            foundCount = 0
        }
    }

    private fun fail(error: Throwable) {
        failed = true
        synchronized(maskLock) {
            val dangling = latest?.mask
            if (dangling != null && dangling !== claimedMask) dangling.recycle()
            latest = null
        }
        Log.w(TAG, "MT realtime engine failed; color-estimate fallback stays active", error)
        if (!closed.get()) onError(error)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.execute {
            try {
                engine?.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                engine?.unregisterModule(MTAiEngineType.FACE_MODULE)
                engine?.release()
            } catch (error: RuntimeException) {
                Log.w(TAG, "MT realtime engine close failed", error)
            } finally {
                engine = null
                synchronized(maskLock) {
                    val dangling = latest?.mask
                    if (dangling != null && dangling !== claimedMask) dangling.recycle()
                    latest = null
                }
            }
        }
        executor.shutdown()
    }

    companion object {
        const val TAG = "MtRealtime"
        const val SKIN_INTERVAL = 4L

        /** M3b acceptance counters (logcat READ_LOGS is unreliable on RMX3350). */
        @Volatile var detects = 0L
        @Volatile var detectsWithFaces = 0L

        /** M3b debug: when set, the worker dumps one submitted snapshot as JPEG. */
        @Volatile var dumpDir: java.io.File? = null
        private val dumpDone = AtomicBoolean()

        fun resetCounters() {
            detects = 0L
            detectsWithFaces = 0L
        }

        fun resetDump() {
            dumpDone.set(false)
        }
    }
}
