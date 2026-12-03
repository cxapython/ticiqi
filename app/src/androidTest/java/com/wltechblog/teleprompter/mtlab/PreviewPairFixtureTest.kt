package com.wltechblog.teleprompter.mtlab

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.*
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class PreviewPairFixtureTest {
    @Test fun onlyArmedFrameIsPaired() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(ctx.cacheDir,"preview-frame-pair.zip")
        assumeFalse("Never open or replace a pre-existing diagnostic", listOf("",".new",".bak").any { File(file.path+it).exists() })
        val times = ArrayBlockingQueue<Long>(3)
        lateinit var owner: VideoBeautyProcessor
        try {
            withSyntheticBeautySurface(ctx, Size(160,96), BeautyCameraRoute.M3, BeautySettings(brighten=70),
                read = { times.add(it.timestamp) }, onProcessor = { owner = it }) { post ->
                for (i in 0..2) {
                    if (i == 1) PreviewPair.arm(owner)
                    post { c -> c.drawColor(Color.rgb(198,159,137)); val x = 18f + 30*i
                        c.drawRect(x,0f,x+10f,96f, Paint().apply { color = Color.BLACK }) }
                    val t = requireNotNull(times.poll(5,TimeUnit.SECONDS))
                    if (i == 0) assertFalse(file.exists())
                    if (i == 1) {
                        val deadline = SystemClock.uptimeMillis()+3000
                        while (!file.exists() && SystemClock.uptimeMillis()<deadline) Thread.sleep(10)
                        ZipFile(file).use { zip ->
                            val meta = zip.getInputStream(zip.getEntry("frame.txt")).bufferedReader().use { it.readLines() }
                            assertTrue("preview timestamp $t vs $meta", "timestampNs=$t" in meta)
                            val (raw,out) = listOf("input.png","output.png").map { name ->
                                zip.getInputStream(zip.getEntry(name)).use(BitmapFactory::decodeStream)
                            }
                            for (img in listOf(raw,out)) {
                                assertEquals(160,img.width); assertEquals(96,img.height)
                                assertTrue(Color.red(img.getPixel(52,48)) < 5)
                                assertTrue(Color.red(img.getPixel(82,48)) > 180)
                            }
                            assertEquals(159.0,Color.green(raw.getPixel(90,48)).toDouble(),1.0)
                            assertTrue(Color.green(out.getPixel(90,48)) > Color.green(raw.getPixel(90,48))+4)
                            raw.recycle(); out.recycle()
                        }
                        assertTrue(file.delete())
                    }
                }
            }
            assertFalse(file.exists())
        } finally { PreviewPair.cancel(); file.delete() }
    }
}
