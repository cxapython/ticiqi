// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.mtlab.withSyntheticBeautySurface
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Test

class ClassicPreviewTest {
    @Test fun liveProfileChangeAndRestoreOnSamePreview() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val chart = ClassicFaceChart
        val size = Size(chart.SIZE, chart.SIZE)
        val face = Bitmap.createBitmap(chart.pixels(), chart.SIZE, chart.SIZE, Bitmap.Config.ARGB_8888)
            .apply { density = Bitmap.DENSITY_NONE }
        val reads = LinkedBlockingQueue<ClassicFaceChart.Sample>()
        val evidence = java.util.concurrent.atomic.AtomicReference<CheekRegion?>(chart.cheeks)
        val profiles = chart.profiles
        lateinit var processor: VideoBeautyProcessor
        try {
            withSyntheticBeautySurface(app, size, BeautyCameraRoute.GPU, profiles.first(), read = { image ->
                val plane = image.planes[0]; val buffer = plane.buffer
                reads.add(chart.sample { x, y ->
                    val k = y * plane.rowStride + x * plane.pixelStride
                    fun channel(i: Int) = buffer.get(k+i).toInt() and 255
                    Color.rgb(channel(0), channel(1), channel(2))
                })
            }, onProcessor = { processor = it }, locateCheeks = { evidence.get() }) { post ->
                val samples = (profiles + profiles[2]).map { profile ->
                    processor.updateSettings(profile, editing = true)
                    // One input, one acknowledged PREVIEW output before changing the profile.
                    post { it.drawBitmap(face, 0f, 0f, null) }
                    checkNotNull(reads.poll(8, TimeUnit.SECONDS)) { "No preview output for $profile" }
                }
                // No smoothed-geometry tail: identical input on the very next acknowledged draw.
                val noTone = BeautySettings.Classic.copy(brighten = 0)
                fun frame(settings: BeautySettings, region: CheekRegion?): ClassicFaceChart.Sample {
                    evidence.set(region); processor.updateSettings(settings, editing = true)
                    post { it.drawBitmap(face, 0f, 0f, null) }
                    return checkNotNull(reads.poll(8, TimeUnit.SECONDS))
                }
                val smoothOnly = frame(noTone, chart.cheeks)
                val moved = chart.cheeks.copy(left = FacePoint(.83f,.5f), right = FacePoint(.83f,.5f))
                for (region in listOf(moved, null)) {
                    val oldSite = frame(BeautySettings.Classic, region)
                    check(kotlin.math.abs(oldSite.cheek - smoothOnly.cheek) < 1 &&
                        kotlin.math.abs(oldSite.warmth - smoothOnly.warmth) < 1) { "Residual at old cheek: $oldSite vs $smoothOnly" }
                }
                val dir = File(app.cacheDir, "mtlab-classic-preset").apply { mkdirs() }
                File(dir, "preview.txt").writeText(samples.joinToString("\n"))
                chart.verify(samples.take(4))
                check(kotlin.math.abs(samples.last().cheek - samples[2].cheek) < 1.5) { "Failed to restore linear 50: $samples" }
            }
        } finally { face.recycle() }
    }
}
