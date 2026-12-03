package com.wltechblog.teleprompter.mtlab

import android.graphics.Color
import android.graphics.Paint
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Non-square output is deliberately taller than the input. Sample both ends, not just the centre. */
class MotionViewportTest {
    @Test fun alternatingBarsCoverActualWindow() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val size=Size(352,224); val out=Size(352,320);val xs=intArrayOf(32,100,178,248)
        val csv=StringBuilder("frame,time_ns,y,current,slot0,slot1,slot2,slot3,bg\n"); var bad=0; var trailing=0
        val q=ArrayBlockingQueue<Pair<Long,List<List<Int>>>>(3); MtRtPassthrough.reset()
        try { withSyntheticBeautySurface(ctx,size,BeautyCameraRoute.M3,BeautySettings(skin=60,brighten=50), outputSize=out, read={img->
            val p=img.planes[0];q.add(img.timestamp to listOf(22,156,298).map { y-> (xs.toList()+330).map { x -> p.buffer[y*p.rowStride+x*p.pixelStride].toInt() and 255 } })
        }) { post->
            var last=0L
            repeat(48){ n ->val i=n%4;post { c->c.drawColor(Color.rgb(56,56,56));c.drawRect(xs[i]-10f,0f,xs[i]+10f,224f,Paint().apply {color=Color.WHITE}) }
                val(t,rows)=requireNotNull(q.poll(5,TimeUnit.SECONDS));assertTrue(t>last);last=t
                for((r,v) in rows.withIndex()){ csv.appendLine("$n,$t,${listOf(22,156,298)[r]},$i,${v.joinToString(",")}");if(v[i]<220 || v[4] !in 50..62 || (0..3).any{it!=i && kotlin.math.abs(v[it]-v[4])>5}) bad++;if((0..3).any{it!=i && v[it]>220 && v[4] in 50..62})trailing++ }
                Thread.sleep(30)
            }
        }} finally {File(ctx.cacheDir,"motion-window.csv").writeText(csv.toString())}
        assertEquals(48,MtRtPassthrough.kernelRenders);assertEquals("bad bands; $trailing show a full-strength inactive contour",0,bad)
    }
}
