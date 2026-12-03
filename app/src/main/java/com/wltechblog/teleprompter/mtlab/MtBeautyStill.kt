package com.wltechblog.teleprompter.mtlab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import com.meitu.mtlab.MTAiInterface.MTAiEngineResult
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubAIBeauty.MTSubAIBeauty
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubAIBeauty.MTSubAIBeauty.AIBeautyDataType
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubAIBeauty.MTSubAIBeauty.AIBeautyDeviceType
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubAIBeauty.MTSubAIBeauty.AIBeautyGender
import com.meitu.mtlab.MTAiInterface.MTDoubleChinFixModule.MTDoubleChinFixOption
import com.meitu.mtlab.MTAiInterface.MTFaceModule.MTFaceOption
import com.meitu.mtlab.MTAiInterface.MTFaceModule.attribute.MTGender
import com.meitu.mtlab.MTAiInterface.MTSegmentModule.MTSegmentOption
import com.meitu.mtlab.MTAiInterface.MeituAiEngine
import com.meitu.mtlab.MTAiInterface.MTAiEngineMode
import com.meitu.mtlab.MTAiInterface.common.*

/**
 * Still-image beauty probe. Never invoked from the recorder or application startup.
 *
 * Pipeline (all CPU, no GL):
 *   MTFace (landmarks + gender) -> MTSegment (skin mask) -> beautify.
 *
 * Beautify stage, in order of preference:
 *   1. MTSubAIBeauty (DLBeauty AI denoise) driven by the real zootopia model
 *      family extracted from the official app CDN registry (byte-identical MD5):
 *      zootopia.bin, zootopia_skin.bin, zootopia_skin_low.bin, mad_max1.bin
 *      in assets/MTAiModel/AIBeautyModel/. Any failure falls through to Anatta.
 *   2. MTDoubleChinFix (InceptionBeauty dionysos.bin, shipped in assets) AI warp
 *      (收下巴/下颌) as a pre-stage; face/mask detection then runs on the warped image.
 *   3. CPU re-creation of the Anatta configuration_beauty.plist recipe on top of the
 *      engine-produced skin mask: Blur alpha 0.59, FaceColor brighten alpha 0.7
 *      (levelRangeInv 1.026570), Sharpen alpha 0.5.
 */
internal object MtBeautyStill {
    const val TAG = "MtBeautyM2"

    /** Anatta configuration_beauty.plist recipe values. */
    const val BLUR_ALPHA = 0.59f          // BlurSwitch=1, BlurAlpha=0.59 (磨皮)
    const val BRIGHT_ALPHA = 0.7f         // FaceColorAlpha=0.7, brightAlpha=0.7 (提亮)
    const val LEVEL_RANGE_INV = 1.026570f // FaceColor_levelRangeInv
    const val SHARPEN_ALPHA = 0.5f        // SharpenSwitch=1, SharpenAlpha=0.5
    // Official natural level (SmartBeautyProcessor.n0 level1=80/20/50/25; AutoBeauty
    // filter chain x0.7). MTSubAIBeauty native stores int*0.01f, so 80 -> 0.80 skin
    // denoise coef, 50 -> 0.50 background coef (verified in libMTAiInterface.so
    // mtdlbeauty::EnhanceUtil::SetDenoiseSkinIntensity/SetIntensityDenoiseAlpha).
    const val SKIN_ALPHA = 80             // level1 smooth, scaled to 0-100
    const val BACKGROUND_ALPHA = 50       // level1 sharpen, scaled to 0-100

    class Result(
        val bitmap: Bitmap,
        val faces: Int,
        val genderTop: Int,
        val faceBounds: RectF?,
        val landmarkCount: Int,
        val mask: Mask,
        val viaAiBeauty: Boolean,
    )

    fun beautify(
        context: Context,
        input: Bitmap,
        skinAlpha: Int = SKIN_ALPHA,
        backgroundAlpha: Int = BACKGROUND_ALPHA,
    ): Result {
        val app = context.applicationContext
        Log.i(TAG, "start package=${app.packageName}, input=${input.width}x${input.height}")
        // Same library chain as M1; MTSubAIBeauty lives inside libMTAiInterface.so.
        for (lib in listOf("c++_shared", "fftw3", "yuv", "Manis", "MTAiInterface")) {
            Log.i(TAG, "load.begin $lib")
            System.loadLibrary(lib)
            Log.i(TAG, "load.ok $lib")
        }
        Log.i(TAG, "engine.create.begin image mode")
        // AI pre-stage: InceptionBeauty double-chin/jaw warp (dionysos.bin). Any failure
        // leaves base == input and the rest of the pipeline is unaffected.
        val warped = runAiDoubleChin(app, input)
        val base = warped ?: input
        val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
        try {
            val options = MTAiEngineEnableOption()
            options.faceOption.apply {
                option = MTFaceOption.MT_FACE_ENABLE_FACE or MTFaceOption.MT_FACE_ENABLE_GENDER
                maxFaceNum = 1
                asyncFd = false
            }
            options.segmentOption.apply {
                option = MTSegmentOption.MT_SEGMENT_ENABLE_SKIN or
                    MTSegmentOption.MT_SEGMENT_ENABLE_OUTPUTMASK_SOURCESIZE
                // Still image path has no GL context; ask for CPU mask bytes.
                rtNeedCpuData = true
                // Official chain (MBCAIDenoiseProcessor.getAiEngineSkinMask) feeds
                // MTSubAIBeauty a mask at BITMAP SOURCE SIZE with stride=width; the
                // default segment output comes back 256x256 and leaves the AI denoise
                // nearly invisible. Request the mask at the warped image's size.
                maskWidth = base.width
                maskHeight = base.height
            }
            var rc = engine.registerModule(MTAiEngineType.FACE_MODULE, options.faceOption, app.assets)
            check(rc == 0) { "face.register failed: $rc" }
            Log.i(TAG, "module.register.ok face")
            try {
                rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                check(rc == 0) { "segment.register failed: $rc" }
                Log.i(TAG, "module.register.ok segment")
                try {
                    val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(base))
                    try {
                        val frame = MTAiEngineFrame().apply { colorImage = image; firstFrame = true }
                        val runResult = engine.run(frame, options)
                        checkNotNull(runResult) { "engine.run returned null" }
                        val face = runResult.faceResult?.faces?.firstOrNull()
                        checkNotNull(face) { "no face detected" }
                        val genderTop = face.gender?.top ?: MTGender.MTGenderNone
                        Log.i(
                            TAG, "detect.ok faces=${runResult.faceResult?.faces?.size}, " +
                                "landmarks=${face.facePoints?.size}, genderTop=$genderTop, " +
                                "bounds=${face.faceBounds}"
                        )
                        val mask = requireNotNull(readSkinMask(runResult)) {
                            "skin segment mask unavailable"
                        }
                        val viaAi = runAiBeauty(app, image, face.facePoints ?: emptyArray(), genderTop, mask, skinAlpha, backgroundAlpha)
                        val out = if (viaAi != null) {
                            viaAi
                        } else {
                            Log.i(TAG, "fallback.anatta blur=$BLUR_ALPHA bright=$BRIGHT_ALPHA sharpen=$SHARPEN_ALPHA")
                            anattaBeautify(base, mask)
                        }
                        return Result(
                            bitmap = out,
                            faces = runResult.faceResult?.faces?.size ?: 0,
                            genderTop = genderTop,
                            faceBounds = face.faceBounds,
                            landmarkCount = face.facePoints?.size ?: 0,
                            mask = mask,
                            viaAiBeauty = viaAi != null || warped != null,
                        )
                    } finally {
                        image.release()
                    }
                } finally {
                    engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                }
            } finally {
                engine.unregisterModule(MTAiEngineType.FACE_MODULE)
            }
        } finally {
            engine.release()
            if (warped != null) warped.recycle()
        }
    }

    internal class Mask(val data: ByteArray, val width: Int, val height: Int, val stride: Int)

    private fun readSkinMask(runResult: MTAiEngineResult): Mask? {
        val skin = runResult.segmentResult?.skinSegment ?: return null
        val maskData = skin.maskData ?: return null
        Log.i(TAG, "mask.ok ${skin.width}x${skin.height} stride=${skin.stride} bytes=${maskData.size}")
        return Mask(maskData, skin.width, skin.height, skin.stride)
    }

    /**
     * DLBeauty AI denoise. Returns null when the embedded-downloaded zootopia model
     * cannot be loaded; callers then fall back to the Anatta CPU recipe.
     */
    private fun runAiBeauty(
        app: Context,
        image: MTAiEngineImage,
        facePoints: Array<PointF>,
        genderTop: Int,
        mask: Mask,
        skinAlpha: Int,
        backgroundAlpha: Int,
    ): Bitmap? {
        // JNI reads the mask through GetDirectBufferAddress, which is NULL for a
        // heap-wrapped (non-direct) buffer and crashes native mask consumers. Allocate
        // a direct buffer and copy the mask bytes into it.
        val directMask = java.nio.ByteBuffer.allocateDirect(mask.data.size)
            .put(mask.data)
            .position(0) as java.nio.ByteBuffer
        val maskImage = MTAiEngineImage.createImageFromFormatByteBuffer(
            mask.width, mask.height, directMask, 0, 1, mask.stride,
        ) ?: return null
        val beauty = MTSubAIBeauty(app)
        try {
            beauty.setEnableLog(true)
            // Native loader semantics (verified via setEnableLog): the passed string is a
            // PREFIX, and the loader appends "/AIBeautyModel/zootopia.bin". The real
            // zootopia family is now packaged in assets/MTAiModel/AIBeautyModel/ (models
            // extracted from the official app CDN registry, byte-identical MD5).
            var loaded = false
            var modelTag = "zootopia(default)"
            for (attempt in arrayOf<Pair<String?, String>>(
                "MTAiModel" to "zootopia default prefix (assets present)",
                " " to "official space prefix",
                null to "null",
                "" to "empty",
            )) {
                loaded = beauty.loadModel(attempt.first, AIBeautyDeviceType.AIBEAUTY_DEVICE_CPU_C4, AIBeautyDataType.AIBEAUTY_DATA_TYPE_FLOAT)
                Log.i(TAG, "beauty.loadModel try=$loaded path=${attempt.first?.let { "\"$it\"" }} model=${attempt.second}")
                if (loaded) { modelTag = attempt.second; break }
            }
            if (!loaded) {
                Log.w(TAG, "beauty.loadModel failed: AI beauty model unavailable, falling back")
                return null
            }
            Log.i(TAG, "beauty.loadModel.ok source=$modelTag")
            check(beauty.setDenoiseSkinIntensity(skinAlpha)) { "setDenoiseSkinIntensity failed: $skinAlpha" }
            check(beauty.setIntensityDenoiseAlpha(backgroundAlpha)) { "setIntensityDenoiseAlpha failed: $backgroundAlpha" }
            check(beauty.setSkinMask(maskImage)) { "setSkinMask failed" }
            Log.i(TAG, "beauty.params.ok skin=$skinAlpha background=$backgroundAlpha")
            val gender = when (genderTop) {
                MTGender.MTGenderFemale -> AIBeautyGender.AIBEAUTY_GENDER_FEMALE.value()
                MTGender.MTGenderMale -> AIBeautyGender.AIBEAUTY_GENDER_MALE.value()
                else -> AIBeautyGender.AIBEAUTY_GENDER_CHILD.value()
            }
            val outImage = beauty.run(image, intArrayOf(gender), arrayListOf(facePoints)) ?: return null
            try {
                Log.i(TAG, "beauty.run.ok gender=$gender points=${facePoints.size}")
                return MTAiEngineImageUtils.CreateBitmapFromImage(outImage)
            } finally {
                outImage.release()
            }
        } finally {
            beauty.release()
            maskImage.release()
        }
    }

    /**
     * InceptionBeauty double-chin/jaw AI warp (MTAiModel/InceptionBeautyModel/dionysos.bin).
     * Verified on-device configuration (M2c): FACE + POSEESTIMATION, SEGMENT = SKIN +
     * rtNeedCpuData + mask at image size, DOUBLECHINFIX devType AUTO. Returns null on any
     * failure so callers fall through to the unwarped input.
     */
    private fun runAiDoubleChin(app: Context, input: Bitmap): Bitmap? {
        return try {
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
                    maskWidth = input.width
                    maskHeight = input.height
                }
                options.doubleChinFixOption.apply {
                    option = MTDoubleChinFixOption.MT_DOUBLECHINFIX_ENABLE_DOUBLECHINFIX
                    devType = MTDoubleChinFixOption.MTDoubleChinFixDevType_AUTO
                }
                var rc = engine.registerModule(MTAiEngineType.FACE_MODULE, options.faceOption, app.assets)
                if (rc != 0) {
                    Log.w(TAG, "doublechin.face.register failed: $rc")
                    return null
                }
                try {
                    rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                    if (rc != 0) {
                        Log.w(TAG, "doublechin.segment.register failed: $rc")
                        return null
                    }
                    try {
                        rc = engine.registerModule(MTAiEngineType.DOUBLECHINFIX_MODULE, options.doubleChinFixOption, app.assets)
                        if (rc != 0) {
                            Log.w(TAG, "doublechin.register failed: $rc")
                            return null
                        }
                        val image = MTAiEngineImage.createImageFromBitmap(input) ?: return null
                        try {
                            val frame = MTAiEngineFrame().apply { colorImage = image; firstFrame = true }
                            val dcf = engine.run(frame, options)?.doubleChinFixResult
                            val out = dcf?.doubleChinFixImage
                            Log.i(
                                TAG, "doublechin.run result=${dcf != null} runTime=${dcf?.runTime} " +
                                    "size=${dcf?.size?.width}x${dcf?.size?.height} image=${out != null}"
                            )
                            if (out == null) return null
                            try {
                                return MTAiEngineImageUtils.CreateBitmapFromImage(out)
                            } finally {
                                out.release()
                            }
                        } finally {
                            image.release()
                        }
                    } finally {
                        engine.unregisterModule(MTAiEngineType.DOUBLECHINFIX_MODULE)
                    }
                } finally {
                    engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                }
            } finally {
                engine.release()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "doublechin.unavailable: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /**
     * CPU re-creation of the Anatta configuration_beauty.plist recipe, masked by the
     * engine-produced skin segmentation:
     *   1. 磨皮: 5px box blur blended into skin pixels at BlurAlpha 0.59 x mask weight.
     *   2. 提亮: levels brightening on skin at FaceColor alpha 0.7 x mask weight.
     *   3. 锐化: unsharp mask at SharpenAlpha 0.5, suppressed on skin so smoothing wins.
     */
    internal fun anattaBeautify(input: Bitmap, mask: Mask): Bitmap {
        val w = input.width
        val h = input.height
        val px = IntArray(w * h)
        input.getPixels(px, 0, w, 0, 0, w, h)
        val blurred = boxBlur(px, w, h, radius = 5)
        val out = IntArray(w * h)
        for (i in px.indices) {
            val skinW = maskWeight(mask, i % w, i / w, w, h)
            val o = px[i]
            val b = blurred[i]
            val ro = (o shr 16) and 0xff
            val go = (o shr 8) and 0xff
            val bo = o and 0xff
            val rb = (b shr 16) and 0xff
            val gb = (b shr 8) and 0xff
            val bb = b and 0xff
            // 1. 磨皮 (skin-weighted blur blend)
            val a = BLUR_ALPHA * skinW
            var r = (ro + (rb - ro) * a).toInt()
            var g = (go + (gb - go) * a).toInt()
            var bl = (bo + (bb - bo) * a).toInt()
            // 2. 提亮 (skin-weighted levels)
            val l = BRIGHT_ALPHA * skinW
            r = (r + (levels(r) - r) * l).toInt()
            g = (g + (levels(g) - g) * l).toInt()
            bl = (bl + (levels(bl) - bl) * l).toInt()
            // 3. 锐化 (global unsharp, suppressed on skin)
            val k = SHARPEN_ALPHA * (1f - skinW)
            r = clamp8(r + ((ro - rb) * k).toInt())
            g = clamp8(g + ((go - gb) * k).toInt())
            bl = clamp8(bl + ((bo - bb) * k).toInt())
            out[i] = (0xff shl 24) or (clamp8(r) shl 16) or (clamp8(g) shl 8) or clamp8(bl)
        }
        return Bitmap.createBitmap(out, w, h, input.config ?: Bitmap.Config.ARGB_8888)
    }

    /** Anatta levels: levelRangeInv brightens, levelBlack lifts the floor. */
    private fun levels(v: Int): Int = clamp8((v * LEVEL_RANGE_INV + 255 * 0.025882f * 0.5f).toInt())

    internal fun maskWeight(mask: Mask, x: Int, y: Int, w: Int, h: Int): Float {
        val mx = (x.toFloat() / w * mask.width).toInt().coerceIn(0, mask.width - 1)
        val my = (y.toFloat() / h * mask.height).toInt().coerceIn(0, mask.height - 1)
        val idx = my * mask.stride + mx
        return if (idx < mask.data.size) (mask.data[idx].toInt() and 0xff) / 255f else 0f
    }

    private fun boxBlur(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        // Horizontal pass into a packed long array, vertical pass into the result.
        val acc = LongArray(w * h)
        for (y in 0 until h) {
            var sr = 0L
            var sg = 0L
            var sb = 0L
            val row = y * w
            for (x in -radius..radius) {
                val c = src[row + x.coerceIn(0, w - 1)]
                sr += (c shr 16) and 0xff
                sg += (c shr 8) and 0xff
                sb += c and 0xff
            }
            for (x in 0 until w) {
                acc[row + x] = (sr shl 32) or (sg shl 16) or sb
                val add = src[row + (x + radius + 1).coerceAtMost(w - 1)]
                val sub = src[row + (x - radius).coerceIn(0, w - 1)]
                sr += ((add shr 16) and 0xff) - ((sub shr 16) and 0xff)
                sg += ((add shr 8) and 0xff) - ((sub shr 8) and 0xff)
                sb += (add and 0xff) - (sub and 0xff)
            }
        }
        val out = IntArray(w * h)
        val win = 2 * radius + 1
        for (x in 0 until w) {
            var sr = 0L
            var sg = 0L
            var sb = 0L
            for (y in -radius..radius) {
                val c = acc[y.coerceIn(0, h - 1) * w + x]
                sr += c shr 32
                sg += (c shr 16) and 0xffff
                sb += c and 0xffff
            }
            for (y in 0 until h) {
                out[y * w + x] = ((sr / win).toInt() shl 16) or ((sg / win).toInt() shl 8) or (sb / win).toInt()
                val add = acc[(y + radius + 1).coerceAtMost(h - 1) * w + x]
                val sub = acc[(y - radius).coerceIn(0, h - 1) * w + x]
                sr += (add shr 32) - (sub shr 32)
                sg += ((add shr 16) and 0xffff) - ((sub shr 16) and 0xffff)
                sb += (add and 0xffff) - (sub and 0xffff)
            }
        }
        return out
    }

    private fun clamp8(v: Int): Int = v.coerceIn(0, 255)
}
