package com.wltechblog.teleprompter.mtlab

import android.graphics.Color
import android.graphics.Paint
import android.media.Image
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.BeautyCameraRoute
import com.wltechblog.teleprompter.BeautySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Frame-synchronous moving-bar probe; reads a preview-target surface before encoding or display. */
class MtRtPassthroughAcceptanceTest {
    @Test fun m3ZeroAndEnabledFollowMotion() {
        val direct = probe("direct-surface", BeautyCameraRoute.DIRECT, BeautySettings())
        val zero = probe("m3-zero", BeautyCameraRoute.M3, BeautySettings())
        val enabled = probe("m3-on", BeautyCameraRoute.M3, enabledSettings)
        Log.i(TAG, "M3 zero vs direct witness max RGB delta=${difference(direct, zero)}")
        assertTrue("enabled M3 did not change the neutral witness", difference(zero, enabled) > 5)
    }

    private fun probe(name: String, route: BeautyCameraRoute, settings: BeautySettings): List<Int> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val frames = ArrayBlockingQueue<Sample>(2)
        val bar = Paint().apply { color = Color.rgb(224, 224, 224) }
        val witness = Paint().apply { color = Color.rgb(128, 128, 128) }
        MtRtPassthrough.reset()
        var previous = -1
        var lastTimestamp = 0L
        var maxTrail = 0
        var maxInactive = 0
        var worstContrast = Int.MAX_VALUE
        var lastWitness = emptyList<Int>()
        withSyntheticBeautySurface(app, size, route, settings, read = { check(frames.offer(readSample(it))) }) { post ->
            val start = SystemClock.uptimeMillis()
            repeat(frameCount) { frame ->
                val delay = start + frame * 1_000L / 30 - SystemClock.uptimeMillis()
                if (delay > 0) Thread.sleep(delay)
                // Always change position, including some reversals, with non-overlapping regions.
                val active = sequence[frame % sequence.size]
                post { canvas ->
                    canvas.drawColor(Color.rgb(48, 48, 48))
                    val x = positions[active].toFloat()
                    canvas.drawRect(x - 15, 0f, x + 15, size.height.toFloat(), bar)
                    canvas.drawRect(260f, 0f, 288f, size.height.toFloat(), witness)
                }
                val output = requireNotNull(frames.poll(5, TimeUnit.SECONDS)) { "$name missing output at frame $frame" }
                assertTrue("$name non-increasing timestamp at frame $frame", output.timestamp > lastTimestamp)
                lastTimestamp = output.timestamp
                worstContrast = minOf(worstContrast, output.slots[active].sum() / 3 - output.background.sum() / 3)
                for (inactive in positions.indices.filter { it != active }) {
                    val delta = difference(output.slots[inactive], output.background)
                    maxInactive = maxOf(maxInactive, delta)
                    if (inactive == previous) maxTrail = maxOf(maxTrail, delta)
                }
                lastWitness = output.witness
                previous = active
            }
        }
        val rtFrames = MtRtPassthrough.framesRendered
        val lutFrames = MtRtPassthrough.kernelRenders
        val glErrors = MtRtPassthrough.glErrors
        val kernelErrors = MtRtPassthrough.kernelErrors
        Log.i(TAG, "$name frames=$frameCount maxTrailRgb=$maxTrail maxInactiveRgb=$maxInactive " +
            "minContrast=$worstContrast witnessRgb=$lastWitness rtFrames=$rtFrames lutFrames=$lutFrames " +
            "glErrors=$glErrors kernelErrors=$kernelErrors")
        assertTrue("$name stale or missing moving bar: contrast=$worstContrast", worstContrast >= 60)
        assertTrue("$name previous-slot residual=$maxTrail, inactive residual=$maxInactive", maxInactive <= 3)
        assertEquals("$name GL errors", 0, glErrors + kernelErrors)
        assertFalse("$name RT degraded", MtRtPassthrough.degraded)
        if (route == BeautyCameraRoute.M3) {
            assertEquals("$name RT didn't process every output", frameCount, rtFrames)
            assertEquals("$name LUT didn't process every output", frameCount, lutFrames)
        } else {
            assertEquals(0, rtFrames)
        }
        return lastWitness
    }

    private fun readSample(image: Image): Sample {
        val plane = image.planes.single()
        fun at(x: Int) = List(3) { channel ->
            // Average a 9x9 flat interior patch so this measures residual, not edge interpolation.
            var sum = 0
            for (y in size.height / 2 - 4..size.height / 2 + 4) {
                for (sampleX in x - 4..x + 4) {
                    sum += plane.buffer.get(y * plane.rowStride + sampleX * plane.pixelStride + channel).toInt() and 255
                }
            }
            (sum + 40) / 81
        }
        return Sample(image.timestamp, positions.map(::at), at(307), at(274))
    }

    private fun difference(a: List<Int>, b: List<Int>) = a.zip(b) { x, y -> abs(x - y) }.maxOrNull()!!

    private data class Sample(val timestamp: Long, val slots: List<List<Int>>, val background: List<Int>,
                              val witness: List<Int>)

    private companion object {
        const val TAG = "MtRtMotionProbe"
        const val frameCount = 36
        val size = Size(320, 180)
        val positions = listOf(46, 117, 195)
        val sequence = listOf(0, 1, 2, 1, 0, 2)
        val enabledSettings = BeautySettings(skin = 60, brighten = 50, ruddy = 40, temperature = 60)
    }
}
