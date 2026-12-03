// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import kotlin.math.abs
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Single in-flight inference. No backlog, network, stored images, or camera-sized CPU copies. */
internal class FaceTracker(
    context: Context, private val onError: (Throwable) -> Unit, private val guideForehead: Boolean = false
) : Closeable {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "TeleprompterFace") }
    private val busy = AtomicBoolean()
    private val closed = AtomicBoolean()
    private var landmarker: FaceLandmarker? = null // Owned exclusively by the worker.
    private var segmenter: ForeheadSegmenter? = null
    private var segmenterFailed = false
    private var hairline: HairSample? = null
    @Volatile private var failed = false
    val unavailable get() = failed
    @Volatile var latest: Result? = null
        private set

    private data class HairSample(val timeMs: Long, val generation: Int, val face: FaceGeometry, val guide: HairlineGuide)

    data class Result(
        val generation: Int, val timeMs: Long, val found: Boolean,
        val geometry: FaceGeometry?, val outline: List<FacePoint>
    )

    // Called only from the render thread, like submit() and close().
    fun wantsFrame() = !failed && !closed.get() && !busy.get()

    fun submit(
        image: Bitmap, uv: FloatArray, scaleX: Float, scaleY: Float, timeMs: Long, generation: Int,
        foreheadEnabled: Boolean = guideForehead, outlineEnabled: Boolean = false
    ) {
        if (closed.get() || !busy.compareAndSet(false, true)) {
            image.recycle()
            return
        }
        if (PreviewPair.ENABLED) LiveAb.trackerQueued()
        executor.execute {
            try {
                if (!closed.get()) {
                    val detector = landmarker ?: createDetector().also { landmarker = it }
                    val input = BitmapImageBuilder(image).build()
                    try {
                        val points = detector.detectForVideo(input, timeMs).faceLandmarks().firstOrNull()
                        fun point(index: Int): FacePoint {
                            val mark = requireNotNull(points)[index]
                            val x = mark.x()
                            val y = mark.y()
                            return FacePoint((uv[0] * x + uv[4] * y + uv[12]) * scaleX,
                                (uv[1] * x + uv[5] * y + uv[13]) * scaleY)
                        }
                        val geometry = points?.let { FaceGeometry.fromLandmarks(::point) }
                        val outline = if (outlineEnabled && points != null) FaceGeometry.outlineIndices.map(::point)
                            .takeIf { path -> path.all { it.x.isFinite() && it.y.isFinite() } }.orEmpty() else emptyList()
                        val previousGuide = hairline?.takeIf { it.generation == generation }?.guide ?: HairlineGuide.ESTIMATE
                        val immediate = if (foreheadEnabled && geometry != null) previousGuide.apply(geometry) else geometry
                        val face = Result(generation, timeMs, points != null, immediate, outline)
                        // Status and geometry do not wait for a potentially slow hair mask.
                        latest = face
                        if (foreheadEnabled && geometry != null) {
                            latest = face.copy(geometry = refineForehead(input, uv, scaleX, scaleY, timeMs, generation, geometry))
                        } else {
                            hairline = null
                        }
                    } finally {
                        input.close()
                    }
                }
            } catch (error: RuntimeException) {
                fail(error)
            } catch (error: LinkageError) {
                fail(error)
            } finally {
                image.recycle()
                busy.set(false)
            }
        }
    }

    private fun refineForehead(
        input: MPImage, uv: FloatArray, sx: Float, sy: Float, timeMs: Long, generation: Int, geometry: FaceGeometry
    ): FaceGeometry {
        if (segmenterFailed) return HairlineGuide.ESTIMATE.apply(geometry)
        val previous = hairline?.takeIf { it.generation == generation }
        val moved = previous != null && ((geometry.forehead - previous.face.forehead).length() > geometry.width * 0.20f ||
            abs(geometry.width - previous.face.width) > geometry.width * 0.20f || geometry.down.dot(previous.face.down) < 0.90f)
        if (previous == null || moved || timeMs - previous.timeMs >= 380L) {
            try {
                val worker = segmenter ?: ForeheadSegmenter(appContext).also { segmenter = it }
                hairline = HairSample(timeMs, generation, geometry, worker.measure(input, uv, sx, sy, timeMs, geometry))
            } catch (error: RuntimeException) {
                disableHairGuide(error)
            } catch (error: LinkageError) {
                disableHairGuide(error)
            }
        }
        return (hairline?.guide ?: HairlineGuide.ESTIMATE).apply(geometry)
    }

    private fun disableHairGuide(error: Throwable) {
        // An unsupported segmentation model falls back to a conservative forehead estimate only.
        segmenterFailed = true
        hairline = null
        Log.w("TeleprompterFace", "Hair segmentation disabled for this session", error)
    }

    private fun createDetector(): FaceLandmarker = FaceLandmarker.createFromOptions(
        appContext, FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build())
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(1)
            .setMinFaceDetectionConfidence(0.50f)
            .setMinFacePresenceConfidence(0.50f)
            .setMinTrackingConfidence(0.55f)
            .build()
    )

    fun fail(error: Throwable) {
        failed = true
        latest = null
        if (!closed.get()) onError(error)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.execute {
            try {
                landmarker?.close()
            } catch (error: RuntimeException) {
                Log.w("TeleprompterFace", "Face tracker close failed", error)
            } finally {
                landmarker = null
                try {
                    segmenter?.close()
                } catch (error: RuntimeException) {
                    Log.w("TeleprompterFace", "Hair segmenter close failed", error)
                } finally {
                    segmenter = null
                }
            }
        }
        executor.shutdown()
    }
}
