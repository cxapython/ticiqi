package com.wltechblog.teleprompter.mtlab

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.meitu.mtlab.MTAiInterface.MTAiEngineMode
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
 * Clean re-measure of MTSubAIBeauty with zootopia_skin_low at 1280x720.
 * MtRealtimeDowngradeTest's 13025ms reading was contaminated by a vendor HANS
 * cgroup freeze mid-run; this probe runs 10 frames only and the host keeps the
 * app activity foreground so no freeze can pollute nanoTime.
 */
class MtAiLowTest {
    companion object {
        const val TAG = "MtAiLow"
        const val W = 1280
        const val H = 720
    }

    @Test fun aiBeautyLowCleanRun() {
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

        // One detect pass to obtain points/gender/mask.
        val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
        var mask: MtBeautyStill.Mask? = null
        var points: Array<android.graphics.PointF>? = null
        var genderTop = 0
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
            check(
                engine.registerModule(
                    MTAiEngineType.FACE_MODULE, options.faceOption, app.assets,
                ) == 0,
            )
            try {
                check(
                    engine.registerModule(
                        MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets,
                    ) == 0,
                )
                val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(frame))
                try {
                    val fr = MTAiEngineFrame().apply {
                        colorImage = image
                        firstFrame = false
                    }
                    val rr = engine.run(fr, options)
                    val fc = rr?.faceResult?.faces?.firstOrNull()
                    points = fc?.facePoints
                    genderTop = fc?.gender?.top ?: 0
                    val seg = rr?.segmentResult?.skinSegment
                    if (seg?.maskData != null) {
                        mask = MtBeautyStill.Mask(seg.maskData, seg.width, seg.height, seg.stride)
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
        requireNotNull(mask) { "no skin mask" }
        requireNotNull(points) { "no face points" }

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
            val gender = when (genderTop) {
                com.meitu.mtlab.MTAiInterface.MTFaceModule.attribute.MTGender.MTGenderFemale ->
                    MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_FEMALE.value()
                com.meitu.mtlab.MTAiInterface.MTFaceModule.attribute.MTGender.MTGenderMale ->
                    MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_MALE.value()
                else -> MTSubAIBeauty.AIBeautyGender.AIBEAUTY_GENDER_CHILD.value()
            }
            val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(frame))
            try {
                val samples = LongArray(10)
                for (i in samples.indices) {
                    val t0 = System.nanoTime()
                    beauty.run(image, intArrayOf(gender), arrayListOf(points))?.release()
                    samples[i] = System.nanoTime() - t0
                }
                val ms = samples.map { it / 1_000_000.0 }.sorted()
                val line = String.format(
                    Locale.US,
                    "aibeauty skin_low CLEAN avg=%8.2fms min=%8.2f max=%8.2f n=${ms.size}",
                    ms.average(), ms.first(), ms.last(),
                )
                Log.i(TAG, line)
                val dir = File(app.getExternalFilesDir(null), "mtlab-m2b")
                dir.mkdirs()
                File(dir, "m2b1-ailow.txt").writeText(line + "\n")
                assertTrue(ms.average() > 0)
            } finally {
                image.release()
            }
        } finally {
            beauty.release()
            maskImage?.release()
        }
        frame.recycle()
    }
}
