package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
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
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineImageUtils
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineType
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * M2b-1 realtime-chain performance probe. No CameraX involvement: a synthetic
 * 1280x720 RGBA frame is pushed through candidate realtime modules 100 times each
 * and every stage's per-frame cost is recorded. Budget is 41ms per frame (24fps).
 *
 * Modules measured independently and combined:
 *   face     - MTFace detect + fa_light alignment (VIDEO mode)
 *   segment  - MTSegment VIDEOSKIN (RealtimeSkin.manis), CPU mask out
 *   aibeauty - MTSubAIBeauty zootopia run (points + skin mask from a fixed frame)
 *   reshape  - MTDoubleChinFix (InceptionBeauty dionysos) as the optional warp
 *   chain    - face+segment engine.run + aibeauty.run per frame (the real pipeline)
 *
 * ConvertIn/convertOut (Bitmap <-> MTAiEngineImage) are measured separately so the
 * integration decision knows the full per-frame budget, not just native run cost.
 */
class MtRealtimeBenchTest {
    companion object {
        const val TAG = "MtRealtimeBench"
        const val W = 1280
        const val H = 720
        const val FRAMES = 100
        const val WARMUP = 5
        const val BUDGET_MS = 41.0
    }

    @Test fun realtimeChainBenchmark() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val src = inst.context.assets.open("reshape_portrait.jpg").use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        val frame = Bitmap.createScaledBitmap(src, W, H, true)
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

        // -- convertIn: Bitmap -> MTAiEngineImage (camera frame upload cost) --------
        val convIn = bench("convertIn bitmap->image") {
            MTAiEngineImage.createImageFromBitmap(frame)?.release()
        }

        // -- face: VIDEO mode, detect + fa_light ----------------------------------
        val faceStats: Stats
        run {
            // FACELIGHT register can fail on some engine modes; probe combinations
            // and keep the first that registers so the benchmark still runs.
            val combos = listOf(
                "VIDEO face+facelight" to Pair(MTAiEngineMode.VIDEO,
                    MTFaceOption.MT_FACE_ENABLE_FACE or MTFaceOption.MT_FACE_ENABLE_FACELIGHT),
                "VIDEO face only" to Pair(MTAiEngineMode.VIDEO, MTFaceOption.MT_FACE_ENABLE_FACE),
                "IMAGE face+facelight" to Pair(MTAiEngineMode.IMAGE,
                    MTFaceOption.MT_FACE_ENABLE_FACE or MTFaceOption.MT_FACE_ENABLE_FACELIGHT),
                "IMAGE face only" to Pair(MTAiEngineMode.IMAGE, MTFaceOption.MT_FACE_ENABLE_FACE),
            )
            var picked: String? = null
            var pickedOpt: MTAiEngineEnableOption? = null
            var engine: MeituAiEngine? = null
            for ((name, cfg) in combos) {
                val e = MeituAiEngine(app, cfg.first)
                val o = MTAiEngineEnableOption()
                o.faceOption.apply {
                    option = cfg.second
                    maxFaceNum = 1
                    asyncFd = false
                }
                val rc = e.registerModule(MTAiEngineType.FACE_MODULE, o.faceOption, app.assets)
                Log.i(TAG, "face.register try=$name rc=$rc")
                if (rc == 0) {
                    picked = name
                    pickedOpt = o
                    engine = e
                    break
                }
                e.release()
            }
            checkNotNull(engine) { "no face option combination registers" }
            Log.i(TAG, "face.register.ok combo=$picked")
            val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(frame))
            try {
                faceStats = bench("face detect+fa_light") {
                    val fr = MTAiEngineFrame().apply { colorImage = image; firstFrame = false }
                    engine.run(fr, pickedOpt)
                }
            } finally {
                image.release()
                engine.unregisterModule(MTAiEngineType.FACE_MODULE)
                engine.release()
            }
        }

        // -- segment: VIDEOSKIN realtime skin mask --------------------------------
        val segmentStats: Stats
        var cachedMask: MtBeautyStill.Mask? = null
        var cachedPoints: Array<android.graphics.PointF>? = null
        var cachedGender = 0
        run {
            // VIDEO-mode FACE register fails on this build (rc=-1, verified in the
            // face probe); IMAGE mode is the working realtime configuration.
            val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
            try {
                val options = MTAiEngineEnableOption()
                options.faceOption.apply {
                    option = MTFaceOption.MT_FACE_ENABLE_FACE or MTFaceOption.MT_FACE_ENABLE_GENDER
                    maxFaceNum = 1
                    asyncFd = false
                }
                options.segmentOption.apply {
                    option = MTSegmentOption.MT_SEGMENT_ENABLE_VIDEOSKIN or
                        MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                    rtNeedCpuData = true
                    maskWidth = W
                    maskHeight = H
                }
                registerFaceTolerant(app, engine, options, "segment")
                try {
                    // VIDEOSKIN is the realtime skin model; fall back to still SKIN.
                    var rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                    Log.i(TAG, "segment.register try=videoskin rc=$rc")
                    if (rc != 0) {
                        options.segmentOption.option =
                            MTSegmentOption.MT_SEGMENT_ENABLE_SKIN or
                            MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                        rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                        Log.i(TAG, "segment.register try=skin rc=$rc")
                    }
                    check(rc == 0) { "segment.register failed: $rc" }
                    val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(frame))
                    try {
                        segmentStats = bench("segment videoskin") {
                            val fr = MTAiEngineFrame().apply { colorImage = image; firstFrame = false }
                            engine.run(fr, options)
                        }
                        // Cache a representative face+mask for the aibeauty probe.
                        val fr = MTAiEngineFrame().apply { colorImage = image; firstFrame = false }
                        val rr = engine.run(fr, options)
                        val face = rr?.faceResult?.faces?.firstOrNull()
                        cachedPoints = face?.facePoints
                        cachedGender = face?.gender?.top ?: 0
                        val seg = rr?.segmentResult?.skinSegment
                        if (seg?.maskData != null) {
                            cachedMask = MtBeautyStill.Mask(seg.maskData, seg.width, seg.height, seg.stride)
                            Log.i(TAG, "cached mask ${seg.width}x${seg.height} points=${cachedPoints?.size} gender=$cachedGender")
                        } else {
                            Log.w(TAG, "cached mask unavailable; aibeauty probe skipped")
                        }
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

        // -- aibeauty: zootopia run at 720p ---------------------------------------
        var aiStats: Stats? = null
        var outImageSample: MTAiEngineImage? = null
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
                Log.i(TAG, "aibeauty.loadModel ok=$loaded")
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
                    aiStats = bench("aibeauty zootopia run") {
                        val out = beauty.run(image, intArrayOf(gender), arrayListOf(points))
                        out?.release()
                    }
                    outImageSample = beauty.run(image, intArrayOf(gender), arrayListOf(points))
                } finally {
                    image.release()
                }
            } finally {
                beauty.release()
                maskImage?.release()
            }
        }

        // -- convertOut: MTAiEngineImage -> Bitmap ---------------------------------
        var convOut: Stats? = null
        if (outImageSample != null) {
            convOut = bench("convertOut image->bitmap") {
                MTAiEngineImageUtils.CreateBitmapFromImage(outImageSample)?.recycle()
            }
            outImageSample.release()
        }

        // -- reshape: DoubleChinFix (dionysos) optional warp ----------------------
        var reshapeStats: Stats? = null
        run {
            try {
                // IMAGE mode is the verified doublechin path (M2c); measure it as-is.
                val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
                try {
                    val options = MTAiEngineEnableOption()
                    options.faceOption.apply {
                        option = MTFaceOption.MT_FACE_ENABLE_FACE or MTFaceOption.MT_FACE_ENABLE_POSEESTIMATION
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
                    var rc = engine.registerModule(MTAiEngineType.FACE_MODULE, options.faceOption, app.assets)
                    check(rc == 0) { "face.register failed: $rc" }
                    try {
                        rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                        check(rc == 0) { "segment.register failed: $rc" }
                        try {
                            rc = engine.registerModule(
                                MTAiEngineType.DOUBLECHINFIX_MODULE, options.doubleChinFixOption, app.assets,
                            )
                            check(rc == 0) { "doublechin.register failed: $rc" }
                            val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(frame))
                            try {
                                reshapeStats = bench("reshape doublechinfix") {
                                    val fr = MTAiEngineFrame().apply { colorImage = image; firstFrame = false }
                                    engine.run(fr, options)?.doubleChinFixResult?.doubleChinFixImage?.release()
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
                Log.w(TAG, "reshape probe unavailable: ${t.message}")
            }
        }

        // -- chain: convertIn + face+segment + aibeauty + convertOut ---------------
        var chainStats: Stats? = null
        if (mask != null && points != null) {
            val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
            try {
                val options = MTAiEngineEnableOption()
                options.faceOption.apply {
                    option = MTFaceOption.MT_FACE_ENABLE_FACE or MTFaceOption.MT_FACE_ENABLE_GENDER
                    maxFaceNum = 1
                    asyncFd = false
                }
                options.segmentOption.apply {
                    option = MTSegmentOption.MT_SEGMENT_ENABLE_VIDEOSKIN or
                        MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                    rtNeedCpuData = true
                    maskWidth = W
                    maskHeight = H
                }
                registerFaceTolerant(app, engine, options, "segment")
                try {
                    // VIDEOSKIN is the realtime skin model; fall back to still SKIN.
                    var rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                    Log.i(TAG, "segment.register try=videoskin rc=$rc")
                    if (rc != 0) {
                        options.segmentOption.option =
                            MTSegmentOption.MT_SEGMENT_ENABLE_SKIN or
                            MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                        rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                        Log.i(TAG, "segment.register try=skin rc=$rc")
                    }
                    check(rc == 0) { "segment.register failed: $rc" }
                    val directMask = java.nio.ByteBuffer.allocateDirect(mask.data.size)
                        .put(mask.data).position(0) as java.nio.ByteBuffer
                    val maskImage = MTAiEngineImage.createImageFromFormatByteBuffer(
                        mask.width, mask.height, directMask, 0, 1, mask.stride,
                    )
                    val beauty = MTSubAIBeauty(app)
                    try {
                        check(
                            beauty.loadModel(
                                "MTAiModel",
                                MTSubAIBeauty.AIBeautyDeviceType.AIBEAUTY_DEVICE_CPU_C4,
                                MTSubAIBeauty.AIBeautyDataType.AIBEAUTY_DATA_TYPE_FLOAT,
                            ),
                        )
                        beauty.setDenoiseSkinIntensity(MtBeautyStill.SKIN_ALPHA)
                        beauty.setIntensityDenoiseAlpha(MtBeautyStill.BACKGROUND_ALPHA)
                        check(beauty.setSkinMask(maskImage))
                        chainStats = bench("chain full pipeline") {
                            val image = MTAiEngineImage.createImageFromBitmap(frame) ?: return@bench
                            try {
                                val fr = MTAiEngineFrame().apply { colorImage = image; firstFrame = false }
                                val rr = engine.run(fr, options)
                                val fc = rr?.faceResult?.faces?.firstOrNull()
                                val pts = fc?.facePoints ?: points
                                val g = when (fc?.gender?.top) {
                                    com.meitu.mtlab.MTAiInterface.MTFaceModule.attribute.MTGender.MTGenderFemale ->
                                        MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_FEMALE.value()
                                    com.meitu.mtlab.MTAiInterface.MTFaceModule.attribute.MTGender.MTGenderMale ->
                                        MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_MALE.value()
                                    else -> MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_CHILD.value()
                                }
                                val out = beauty.run(image, intArrayOf(g), arrayListOf(pts)) ?: return@bench
                                try {
                                    MTAiEngineImageUtils.CreateBitmapFromImage(out)?.recycle()
                                } finally {
                                    out.release()
                                }
                            } finally {
                                image.release()
                            }
                        }
                    } finally {
                        beauty.release()
                        maskImage?.release()
                        engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                    }
                } finally {
                    engine.unregisterModule(MTAiEngineType.FACE_MODULE)
                }
            } finally {
                engine.release()
            }
        }

        // -- summary ---------------------------------------------------------------
        val verdict = StringBuilder("VERDICT budget=${BUDGET_MS}ms\n")
        val all = listOfNotNull(
            convIn, faceStats, segmentStats, aiStats, convOut, reshapeStats, chainStats,
        )
        for (s in all) {
            verdict.append(String.format(Locale.US, "%-28s avg=%7.2fms %s\n", s.label, s.avgMs, if (s.avgMs <= BUDGET_MS) "PASS" else "OVER"))
        }
        Log.i(TAG, verdict.toString())
        report.append(verdict)
        val dir = File(app.getExternalFilesDir(null), "mtlab-m2b")
        dir.mkdirs()
        File(dir, "m2b1-benchmark.txt").writeText(report.toString())
        Log.i(TAG, "report.saved ${dir.absolutePath}/m2b1-benchmark.txt")
        frame.recycle()
        assertTrue("benchmark completed", all.isNotEmpty())
    }

    /** Register FACE, retrying with FACELIGHT variants stripped when rc != 0. */
    private fun registerFaceTolerant(
        app: android.content.Context,
        engine: MeituAiEngine,
        options: MTAiEngineEnableOption,
        tag: String,
    ): Int {
        val base = options.faceOption.option
        val variants = listOf(
            base,
            base or MTFaceOption.MT_FACE_ENABLE_FACELIGHT,
            base and MTFaceOption.MT_FACE_ENABLE_FACELIGHT.inv(),
            MTFaceOption.MT_FACE_ENABLE_FACE,
        ).distinct()
        for (variant in variants) {
            options.faceOption.option = variant
            val rc = engine.registerModule(MTAiEngineType.FACE_MODULE, options.faceOption, app.assets)
            Log.i(TAG, "face.register[$tag] try=$variant rc=$rc")
            if (rc == 0) return 0
        }
        throw IllegalStateException("face.register[$tag] failed on all variants")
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
