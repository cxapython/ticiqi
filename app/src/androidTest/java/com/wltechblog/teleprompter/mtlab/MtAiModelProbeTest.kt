package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * M2c: probe the newly installed AI models (bcc.manis / dionysos.bin / COLOR_AC_GL bins)
 * and record evidence. Probes whose models are absent (ColorToningEW) are allowed to fail;
 * the failure reason is logged under MtBeautyM2 instead of failing the run.
 */
class MtAiModelProbeTest {
    @Test fun probeNewlyInstalledAiModels() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val input = inst.context.assets.open("reshape_portrait.jpg").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val dir = File(inst.targetContext.getExternalFilesDir(null), "mtlab-m2")
        dir.mkdirs()
        try {
            // Baseline CPU pass supplies the skin mask used by every metric below.
            val baseline = MtBeautyStill.beautify(inst.targetContext, input)
            val mask = baseline.mask
            val beforeVar = skinGrayVariance(input, mask)
            val cpuVar = skinGrayVariance(baseline.bitmap, mask)
            Log.i(MtAiModelProbe.TAG, "baseline skinVar.before=$beforeVar skinVar.cpu=$cpuVar ai=${baseline.viaAiBeauty}")
            baseline.bitmap.recycle()

            // Experiment 2: SkinBCC detection (bcc.manis at engine default path).
            val bcc = runProbe("bcc") { MtAiModelProbe.probeBcc(inst.targetContext, input) }
            assertTrue("SkinBCC probe failed (bcc.manis installed, must run)", bcc != null)

            // Experiment 3: DoubleChinFix module backed by InceptionBeautyModel/dionysos.bin.
            // Not fatal: if the module runs but emits no image we still want the ColorAC probes.
            val chin = runProbe("doublechin") { MtAiModelProbe.probeDoubleChin(inst.targetContext, input) }
            if (chin != null) {
                savePng(File(dir, "doublechin_after.png"), chin)
                logMetrics("doublechin", input, chin, mask, beforeVar)
                chin.recycle()
            } else {
                Log.w(MtAiModelProbe.TAG, "doublechin produced no image (dionysos.bin loaded, run ok, image=false)")
            }

            // Experiment 1a: ColorToningEW with the engine-default mtctenhance models.
            // mtctenhance ships no files; failure here is documented, not fatal.
            val ew = runProbe("colortoningEW") { MtAiModelProbe.probeColorToningEW(inst.targetContext, input) }
            if (ew != null) {
                savePng(File(dir, "colortoning_ew_after.png"), ew)
                logMetrics("colortoningEW", input, ew, mask, beforeVar)
                ew.recycle()
            } else {
                Log.w(MtAiModelProbe.TAG, "colortoningEW unavailable (mtctenhance models absent)")
            }

            // Experiment 1b: ColorAC via loadDataModel with pulled COLOR_AC_GL blobs.
            for (label in listOf("colorac_nidoqueen_rt.bin", "colorac_psyduck.bin")) {
                val bytes = inst.context.assets.open("mtai/$label").use { it.readBytes() }
                val ac = runProbe("colorAC:$label") { MtAiModelProbe.probeColorAC(inst.targetContext, input, bytes, label) }
                if (ac != null) {
                    savePng(File(dir, "colorac_${label.removeSuffix(".bin")}_after.png"), ac)
                    logMetrics("colorAC:$label", input, ac, mask, beforeVar)
                    ac.recycle()
                }
            }
            Log.i(MtAiModelProbe.TAG, "evidence.saved ${dir.absolutePath}")
        } finally {
            input.recycle()
        }
    }

    private fun <T> runProbe(name: String, block: () -> T): T? {
        return try {
            Log.i(MtAiModelProbe.TAG, "probe.begin $name")
            block()
        } catch (t: Throwable) {
            Log.e(MtAiModelProbe.TAG, "probe.failed $name: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    private fun logMetrics(name: String, input: Bitmap, output: Bitmap, mask: MtBeautyStill.Mask, beforeVar: Double) {
        val diff = diffRatio(input, output)
        val afterVar = skinGrayVariance(output, mask)
        Log.i(
            MtAiModelProbe.TAG,
            "metrics name=$name diff=$diff skinVar.before=$beforeVar skinVar.after=$afterVar " +
                "size=${output.width}x${output.height}",
        )
    }

    private fun diffRatio(a: Bitmap, b: Bitmap): Double {
        if (a.width != b.width || a.height != b.height) return -1.0
        val w = a.width
        val h = a.height
        val pa = IntArray(w * h).also { a.getPixels(it, 0, w, 0, 0, w, h) }
        val pb = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var diff = 0L
        for (i in pa.indices) if (pa[i] != pb[i]) diff++
        return diff.toDouble() / pa.size
    }

    private fun skinGrayVariance(bmp: Bitmap, mask: MtBeautyStill.Mask): Double {
        var sum = 0.0
        var sq = 0.0
        var n = 0L
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                if (MtBeautyStill.maskWeight(mask, x, y, bmp.width, bmp.height) < 0.5f) continue
                val c = bmp.getPixel(x, y)
                val g = (0.299 * ((c shr 16) and 0xff) + 0.587 * ((c shr 8) and 0xff) + 0.114 * (c and 0xff))
                sum += g
                sq += g * g
                n++
            }
        }
        check(n > 0) { "no skin pixels in mask" }
        val mean = sum / n
        return sq / n - mean * mean
    }

    private fun savePng(file: File, bitmap: Bitmap) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
