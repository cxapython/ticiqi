package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max

class MtBeautyStillTest {
    @Test fun beautifiesPortraitStill() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val src = inst.context.assets.open("reshape_portrait.jpg").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        // reshape_portrait.jpg is natively 224x224 (both it and the wakata variant);
        // scale it up 4x so the AI denoise has enough pixels to produce a visible effect.
        val clean = Bitmap.createScaledBitmap(src, src.width * 4, src.height * 4, true)
        Log.i(MtBeautyStill.TAG, "input.upscaled ${src.width}x${src.height} -> ${clean.width}x${clean.height}")
        src.recycle()
        // zootopia is a DENOISER (native log: DenoiseImage3_en). On a clean upscaled
        // image there is no noise to remove and its effect is near-zero; add controlled
        // Gaussian grain so the denoise has something to work on and the before/after
        // difference is both measurable and visible to the naked eye.
        val input = addNoise(clean, sigma = 14.0, seed = 20261202L)
        Log.i(MtBeautyStill.TAG, "input.noise sigma=14.0")
        try {
            val result = MtBeautyStill.beautify(inst.targetContext, input)
            try {
                val output = result.bitmap
                assertTrue(
                    "size changed: in=${input.width}x${input.height} out=${output.width}x${output.height}",
                    input.width == output.width && input.height == output.height,
                )

                // 1. Output must actually differ from the input.
                val changed = changedPixelRatio(input, output)
                assertTrue("output identical to input (changed=$changed)", changed > 0.0)
                val meanAmp = meanAmplitude(input, output)

                // 2. Texture-preserving smoothing metric: Laplacian high-frequency
                // energy over actual skin pixels (mask weight > 0.5) must drop.
                val beforeLap = skinLapEnergy(input, result.mask)
                val afterLap = skinLapEnergy(output, result.mask)
                val lapDrop = (beforeLap - afterLap) / beforeLap
                Log.i(
                    MtBeautyStill.TAG,
                    "metrics changed=$changed meanAmp=$meanAmp " +
                        "lap.before=$beforeLap lap.after=$afterLap lap.drop=$lapDrop " +
                        "faces=${result.faces} gender=${result.genderTop} " +
                        "mask=${result.mask.width}x${result.mask.height} ai=${result.viaAiBeauty}",
                )
                assertTrue(
                    "skin high-frequency energy did not drop: before=$beforeLap after=$afterLap",
                    afterLap < beforeLap,
                )

                // Before/after PNGs for manual review (pulled to build/mtlab-m2/ afterwards).
                val dir = File(inst.targetContext.getExternalFilesDir(null), "mtlab-m2")
                dir.mkdirs()
                savePng(File(dir, "beauty_before.png"), input)
                savePng(File(dir, "beauty_after.png"), output)
                Log.i(MtBeautyStill.TAG, "evidence.saved ${dir.absolutePath}")
            } finally {
                result.bitmap.recycle()
            }
        } catch (e: Throwable) {
            Log.e(MtBeautyStill.TAG, "probe.failed", e)
            throw e
        } finally {
            input.recycle()
        }
    }

    /** Add reproducible per-channel Gaussian grain to a bitmap copy. */
    private fun addNoise(src: Bitmap, sigma: Double, seed: Long): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
        val rnd = java.util.Random(seed)
        for (i in px.indices) {
            val c = px[i]
            val r = (((c shr 16) and 0xff) + rnd.nextGaussian() * sigma).toInt().coerceIn(0, 255)
            val g = (((c shr 8) and 0xff) + rnd.nextGaussian() * sigma).toInt().coerceIn(0, 255)
            val b = ((c and 0xff) + rnd.nextGaussian() * sigma).toInt().coerceIn(0, 255)
            px[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(px, w, h, src.config ?: Bitmap.Config.ARGB_8888)
    }

    /** Ratio of pixels whose max per-channel |diff| exceeds a visible threshold. */
    private fun changedPixelRatio(a: Bitmap, b: Bitmap, threshold: Int = 8): Double {
        val w = a.width
        val h = a.height
        val pa = IntArray(w * h).also { a.getPixels(it, 0, w, 0, 0, w, h) }
        val pb = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var changed = 0L
        for (i in pa.indices) {
            val ca = pa[i]
            val cb = pb[i]
            val d = max(
                max(abs(((ca shr 16) and 0xff) - ((cb shr 16) and 0xff)), abs(((ca shr 8) and 0xff) - ((cb shr 8) and 0xff))),
                abs((ca and 0xff) - (cb and 0xff)),
            )
            if (d > threshold) changed++
        }
        return changed.toDouble() / pa.size
    }

    /** Mean per-pixel amplitude: average over all pixels of max per-channel |diff|. */
    private fun meanAmplitude(a: Bitmap, b: Bitmap): Double {
        val w = a.width
        val h = a.height
        val pa = IntArray(w * h).also { a.getPixels(it, 0, w, 0, 0, w, h) }
        val pb = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var sum = 0L
        for (i in pa.indices) {
            val ca = pa[i]
            val cb = pb[i]
            val d = max(
                max(abs(((ca shr 16) and 0xff) - ((cb shr 16) and 0xff)),
                    abs(((ca shr 8) and 0xff) - ((cb shr 8) and 0xff))),
                abs((ca and 0xff) - (cb and 0xff)),
            )
            sum += d
        }
        return sum.toDouble() / pa.size
    }

    /**
     * Mean squared Laplacian ([0,1,0;1,-4,1;0,1,0]) of grayscale over skin pixels
     * (mask weight > 0.5). Sensitive to retained skin texture, unlike plain variance.
     */
    private fun skinLapEnergy(bmp: Bitmap, mask: MtBeautyStill.Mask): Double {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
        val gray = IntArray(w * h) { i ->
            val c = px[i]
            (0.299 * ((c shr 16) and 0xff) + 0.587 * ((c shr 8) and 0xff) + 0.114 * (c and 0xff)).toInt()
        }
        var sum = 0.0
        var n = 0L
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                if (MtBeautyStill.maskWeight(mask, x, y, w, h) < 0.5f) continue
                val lap = 4 * gray[y * w + x] - gray[y * w + x - 1] - gray[y * w + x + 1] -
                    gray[(y - 1) * w + x] - gray[(y + 1) * w + x]
                sum += lap.toDouble() * lap
                n++
            }
        }
        check(n > 0) { "no skin pixels in mask" }
        return sum / n
    }

    private fun savePng(file: File, bitmap: Bitmap) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
