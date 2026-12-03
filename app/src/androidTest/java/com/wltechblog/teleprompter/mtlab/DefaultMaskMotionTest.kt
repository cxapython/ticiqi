package com.wltechblog.teleprompter.mtlab

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.BeautyCameraRoute
import com.wltechblog.teleprompter.BeautySettings
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Default route, without a diagnostic selection. Alternate a portrait and a bare gray field. */
class DefaultMaskMotionTest {
    @Test fun normalCamera() = checkPreview(BeautyCameraRoute.GPU)
    @Test fun nativeCamera() = checkPreview(BeautyCameraRoute.M3)

    private fun checkPreview(route: BeautyCameraRoute) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val face = inst.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)
        val queue = ArrayBlockingQueue<IntArray>(2)
        MtRealtimeEngine.resetCounters()
        MtRtPassthrough.reset()
        try {
            withSyntheticBeautySurface(inst.targetContext, Size(320, 224), route,
                BeautySettings(skin = 60, brighten = 50), onProcessor = { it.setMtEnabled(true) }, read = { image ->
                    val plane = image.planes[0]
                    val buf = plane.buffer
                    fun red(x: Int, y: Int) = buf[y * plane.rowStride + x * plane.pixelStride].toInt() and 255
                    queue.add(IntArray(321) { i -> if (i == 320) red(310, 211) else
                        red((if (i < 160) 41 else 201) + i % 10 * 8, 54 + i % 160 / 10 * 7) })
                }) { post ->
                var first: IntArray? = null
                var stableChanges = 0
                repeat(84) { frame ->
                    val right = frame >= 36 && (frame - 36) % 24 < 12
                    val x = if (right) 164 else 4
                    post { c ->
                        c.drawColor(Color.rgb(158,158,158))
                        c.drawBitmap(face, null, Rect(x,30,x+152,191), null)
                    }
                    val pixels = requireNotNull(queue.poll(6, TimeUnit.SECONDS))
                    assertTrue("missing gray background: $route $frame", pixels[320] in 145..172)
                    val old = if (right) 0 else 160
                    val current = 160 - old
                    val range = (current until current+160).map { pixels[it] }
                    assertTrue("missing current portrait: $route $frame", range.max()-range.min()>60)
                    val peak = (old until old+160).maxOf { abs(pixels[it]-pixels[320]) }
                    assertTrue("stale footprint: $route frame=$frame peak=$peak", peak <= 3)
                    if (frame == 0) first = pixels
                    if (frame in 15..35 && (0 until 160).any { abs(pixels[it]-first!![it])>3 }) stableChanges++
                    Thread.sleep(48)
                }
                assertTrue("no live face detection", MtRealtimeEngine.detectsWithFaces > 0)
                assertTrue("no measurable stationary effect after detection: $route", stableChanges >= 3)
                if (route == BeautyCameraRoute.M3) assertTrue("no uploaded masks", MtRtPassthrough.maskInjects > 0)
            }
        } finally { face.recycle() }
    }
}
