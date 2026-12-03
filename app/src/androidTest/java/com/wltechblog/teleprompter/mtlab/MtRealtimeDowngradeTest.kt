package com.wltechblog.teleprompter.mtlab

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.meitu.mtlab.MTAiInterface.MTAiEngineMode
import com.meitu.mtlab.MTAiInterface.MTDoubleChinFixModule.MTDoubleChinFixOption
import com.meitu.mtlab.MTAiInterface.MTFaceModule.MTFaceOption
import com.meitu.mtlab.MTAiInterface.MTSegmentModule.MTSegmentOption
import com.meitu.mtlab.MTAiInterface.MeituAiEngine
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubAIBeauty.MTSubAIBeauty
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineEnableOption
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineFrame
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineImage
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineType
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * M2b-1 downgrade retest. The 100-frame probe (MtRealtimeBenchTest) measured:
 *   convertIn 1.33ms PASS, face+fa_light 14.80ms PASS, convertOut 3.12ms PASS,
 *   segment SKIN 52.71ms OVER, aibeauty zootopia 2153.66ms OVER, reshape 401.22ms OVER.
 * This class applies the instructed downgrades to the over-budget modules:
 *   - segment: assets RealtimeSkin.manis was swapped for the official dl
 *     REALTIMESEG_VIDEOSKIN model (8.3MB); VIDEOSKIN register is retried in
 *     VIDEO and IMAGE modes. Fallback downgrade: SKIN every 4th frame
 *     (interval detection), measured as an amortized per-frame cost.
 *   - aibeauty: assets zootopia_skin.bin was swapped for zootopia_skin_low
 *     (200KB); the run is re-measured at 720p.
 *   - reshape doublechinfix: measured amortized with interval runs (every 8/16
 *     frames) since the single-shot cost is 401ms.
 * Runs only 30 timed frames per section to stay under the vendor HANS freezer
 * window; single-shot numbers are reported alongside MtRealtimeBenchTest's
 * 100-frame originals.
 */
class MtRealtimeDowngradeTest {
    companion object {
        const val TAG = "MtRtDowngrade"
        const val W = 1280
        const val H = 720
        const val FRAMES = 30
        const val WARMUP = 3
        const val BUDGET_MS = 41.0
    }

    @Test fun downgradedModulesBenchmark() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val src = inst.context.assets.open("reshape_portrait.jpg").use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        val frame = android.graphics.Bitmap.createScaledBitmap(src, W, H, true)
        src.recycle()
        for (lib in listOf("c++_shared", "fftw3", "yuv", "Manis", "MTAiInterface")) {
            System.loadLibrary(lib)
        }
        val report = StringBuilder()
        fun bench(label: String, frames: Int = FRAMES, block: () -> Unit): Stats {
            repeat(WARMUP) { block() }
            val samples = LongArray(frames)
            for (i in 0 until frames) {
                val t0 = System.nanoTime()
                block()
                samples[i] = System.nanoTime() - t0
            }
            val s = Stats(label, samples)
            Log.i(TAG, s.line())
            report.append(s.line()).append('\n')
            return s
        }

        val stats = mutableListOf<Stats>()

        // -- VIDEOSKIN probes with the dl official realtime model ----------------
        for (mode in listOf(MTAiEngineMode.VIDEO, MTAiEngineMode.IMAGE)) {
            val label = if (mode == MTAiEngineMode.VIDEO) "VIDEO" else "IMAGE"
            val engine = MeituAiEngine(app, mode)
            try {
                val options = MTAiEngineEnableOption()
                options.segmentOption.apply {
                    option = MTSegmentOption.MT_SEGMENT_ENABLE_VIDEOSKIN or
                        MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                    rtNeedCpuData = true
                    maskWidth = W
                    maskHeight = H
                }
                val rc = engine.registerModule(
                    MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets,
                )
                Log.i(TAG, "videoskin.register[$label] rc=$rc")
                if (rc == 0) {
                    val image = requireNotNull(
                        MTAiEngineImage.createImageFromBitmap(frame),
                    )
                    try {
                        stats += bench("videoskin dl model $label") {
                            val fr = MTAiEngineFrame().apply {
                                colorImage = image
                                firstFrame = false
                            }
                            engine.run(fr, options)
                        }
                    } finally {
                        image.release()
                        engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                    }
                } else {
                    engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                }
            } finally {
                engine.release()
            }
        }

        // -- Interval SKIN detection: run SKIN every 4th frame -------------------
        run {
            val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
            try {
                val options = MTAiEngineEnableOption()
                options.segmentOption.apply {
                    option = MTSegmentOption.MT_SEGMENT_ENABLE_SKIN or
                        MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                    rtNeedCpuData = true
                    maskWidth = W
                    maskHeight = H
                }
                val rc = engine.registerModule(
                    MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets,
                )
                Log.i(TAG, "skin.register rc=$rc")
                check(rc == 0)
                val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(frame))
                try {
                    // Amortized cost over 100 frames, detection on every 4th.
                    var runCount = 0
                    stats += bench("skin interval x4 amortized", frames = 100) {
                        if (runCount % 4 == 0) {
                            val fr = MTAiEngineFrame().apply {
                                colorImage = image
                                firstFrame = false
                            }
                            engine.run(fr, options)
                        }
                        runCount++
                    }
                } finally {
                    image.release()
                    engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                }
            } finally {
                engine.release()
            }
        }

        // -- aibeauty with zootopia_skin_low ------------------------------------
        var cachedPoints: Array<android.graphics.PointF>? = null
        var cachedMask: MtBeautyStill.Mask? = null
        var cachedGender = 0
        run {
            // Re-detect face+mask once for the aibeauty probe.
            val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
            try {
                val options = MTAiEngineEnableOption()
                options.faceOption.apply {
                    option = MTFaceOption.MT_FACE_ENABLE_FACE or
                        MTFaceOption.MT_FACE_ENABLE_GENDER
                    maxFaceNum = 1
                    asyncFd = false
                }
                options.segmentOption.apply {
                    option = MTSegmentOption.MT_SEGMENT_ENABLE_SKIN or
                        MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                    rtNeedCpuData = true
                    maskWidth = W
                    maskHeight = H
                }
                val rcF = engine.registerModule(
                    MTAiEngineType.FACE_MODULE, options.faceOption, app.assets,
                )
                Log.i(TAG, "face.register rc=$rcF")
                check(rcF == 0)
                try {
                    val rcS = engine.registerModule(
                        MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets,
                    )
                    check(rcS == 0) { "segment.register failed: $rcS" }
                    val image = requireNotNull(
                        MTAiEngineImage.createImageFromBitmap(frame),
                    )
                    try {
                        val fr = MTAiEngineFrame().apply {
                            colorImage = image
                            firstFrame = false
                        }
                        val rr = engine.run(fr, options)
                        val fc = rr?.faceResult?.faces?.firstOrNull()
                        cachedPoints = fc?.facePoints
                        cachedGender = fc?.gender?.top ?: 0
                        val seg = rr?.segmentResult?.skinSegment
                        if (seg?.maskData != null) {
                            cachedMask = MtBeautyStill.Mask(
                                seg.maskData, seg.width, seg.height, seg.stride,
                            )
                        }
                        Log.i(TAG, "cache mask=${cachedMask != null} points=${cachedPoints?.size}")
                    } finally {
                        image.release()
                        engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                    }
                } finally {
                    engine.unregisterModule(MTAiEngineType.FACE_MODULE)
                }
            } finally {
                engine.release()
            }
        }
        val mask = cachedMask
        val points = cachedPoints
        if (mask != null && points != null) {
            val directMask = java.nio.ByteBuffer.allocateDirect(mask.data.size)
                .put(mask.data).position(0) as java.nio.ByteBuffer
            val maskImage = MTAiEngineImage.createImageFromFormatByteBuffer(
                mask.width, mask.height, directMask, 0, 1, mask.stride,
            )
            val beauty = MTSubAIBeauty(app)
            try {
                val loaded = beauty.loadModel(
                    "MTAiModel",
                    MTSubAIBeauty.AIBeautyDeviceType.AIBEAUTY_DEVICE_CPU_C4,
                    MTSubAIBeauty.AIBeautyDataType.AIBEAUTY_DATA_TYPE_FLOAT,
                )
                Log.i(TAG, "aibeauty.low loadModel ok=$loaded")
                check(loaded)
                beauty.setDenoiseSkinIntensity(MtBeautyStill.SKIN_ALPHA)
                beauty.setIntensityDenoiseAlpha(MtBeautyStill.BACKGROUND_ALPHA)
                check(beauty.setSkinMask(maskImage))
                val gender = when (cachedGender) {
                    com.meitu.mtlab.MTAiInterface.MTFaceModule.attribute.MTGender.MTGenderFemale ->
                        MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_FEMALE.value()
                    com.meitu.mtlab.MTAiInterface.MTFaceModule.attribute.MTGender.MTGenderMale ->
                        MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_MALE.value()
                    else -> MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_CHILD.value()
                }
                val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(frame))
                try {
                    // 12 frames are enough to prove the order of magnitude here.
                    stats += bench("aibeauty skin_low run", frames = 12) {
                        beauty.run(image, intArrayOf(gender), arrayListOf(points))?.release()
                    }
                } finally {
                    image.release()
                }
            } finally {
                beauty.release()
                maskImage?.release()
            }
        }

        // -- reshape amortized: doublechinfix every 8th and 16th frame -----------
        for (interval in listOf(8, 16)) {
            try {
                val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
                try {
                    val options = MTAiEngineEnableOption()
                    options.faceOption.apply {
                        option = MTFaceOption.MT_FACE_ENABLE_FACE or
                            MTFaceOption.MT_FACE_ENABLE_POSEESTIMATION
                        maxFaceNum = 1
                        asyncFd = false
                    }
                    options.segmentOption.apply {
                        option = MTSegmentOption.MT_SEGMENT_ENABLE_SKIN
                        rtNeedCpuData = true
                        maskWidth = W
                        maskHeight = H
                    }
                    options.doubleChinFixOption.apply {
                        option = MTDoubleChinFixOption.MT_DOUBLECHINFIX_ENABLE_DOUBLECHINFIX
                        devType = MTDoubleChinFixOption.MTDoubleChinFixDevType_AUTO
                    }
                    var rc = engine.registerModule(
                        MTAiEngineType.FACE_MODULE, options.faceOption, app.assets,
                    )
                    check(rc == 0)
                    try {
                        rc = engine.registerModule(
                            MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets,
                        )
                        check(rc == 0)
                        try {
                            rc = engine.registerModule(
                                MTAiEngineType.DOUBLECHINFIX_MODULE,
                                options.doubleChinFixOption,
                                app.assets,
                            )
                            check(rc == 0)
                            val image = requireNotNull(
                                MTAiEngineImage.createImageFromBitmap(frame),
                            )
                            try {
                                var runCount = 0
                                stats += bench("reshape interval x$interval", frames = 24) {
                                    if (runCount % interval == 0) {
                                        val fr = MTAiEngineFrame().apply {
                                            colorImage = image
                                            firstFrame = false
                                        }
                                        engine.run(fr, options)
                                            ?.doubleChinFixResult
                                            ?.doubleChinFixImage
                                            ?.release()
                                    }
                                    runCount++
                                }
                            } finally {
                                image.release()
                                engine.unregisterModule(MTAiEngineType.DOUBLECHINFIX_MODULE)
                            }
                        } finally {
                            engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                        }
                    } finally {
                        engine.unregisterModule(MTAiEngineType.FACE_MODULE)
                    }
                } finally {
                    engine.release()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "reshape x$interval unavailable: ${t.message}")
            }
        }

        // -- summary --------------------------------------------------------------
        val verdict = StringBuilder("VERDICT budget=${BUDGET_MS}ms\n")
        for (s in stats) {
            verdict.append(
                String.format(
                    Locale.US, "%-28s avg=%7.2fms %s\n",
                    s.label, s.avgMs, if (s.avgMs <= BUDGET_MS) "PASS" else "OVER",
                ),
            )
        }
        Log.i(TAG, verdict.toString())
        report.append(verdict)
        val dir = File(app.getExternalFilesDir(null), "mtlab-m2b")
        dir.mkdirs()
        File(dir, "m2b1-downgrade.txt").writeText(report.toString())
        Log.i(TAG, "report.saved ${dir.absolutePath}/m2b1-downgrade.txt")
        frame.recycle()
        assertTrue("downgrade benchmark completed", stats.isNotEmpty())
    }

    class Stats(val label: String, samplesNs: LongArray) {
        private val ms = samplesNs.map { it / 1_000_000.0 }.sorted()
        val avgMs = ms.average()
        private val p50 = ms[ms.size / 2]
        private val p95 = ms[(ms.size * 0.95).toInt().coerceAtMost(ms.size - 1)]
        private val max = ms.last()
        fun line(): String = String.format(
            Locale.US, "%-28s avg=%8.2fms p50=%8.2f p95=%8.2f max=%8.2f n=${ms.size}",
            label, avgMs, p50, p95, max,
        )
    }
}
