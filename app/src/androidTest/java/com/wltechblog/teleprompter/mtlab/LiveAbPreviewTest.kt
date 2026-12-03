package com.wltechblog.teleprompter.mtlab

import android.graphics.*
import android.os.SystemClock
import android.util.Size
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.matcher.RootMatchers.isDialog
import org.hamcrest.Matchers.`is`
import androidx.test.espresso.action.ViewActions.click
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** One live producer/processor/output. UI-only host, no physical camera or microphone. */
class LiveAbPreviewTest {
    private data class Sample(val pts:Long,val marker:Int,val warm:Int,val left:Int,val right:Int)
    @Test fun sameOwnerAllPathsAndRecovery() {
        val inst=InstrumentationRegistry.getInstrumentation(); val ctx=inst.targetContext
        val portrait=inst.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)
        val input=Size(320,224);val out=Size(320,288)
        val settings=BeautySettings(skin=60,brighten=50,eyes=12,temperature=65)
        val queue=ArrayBlockingQueue<Sample>(3);lateinit var owner:VideoBeautyProcessor
        MtRtPassthrough.reset(); MtRealtimeEngine.resetCounters();LiveAb.cancel()
        val trace=StringBuilder().appendLine(LiveAb.HEADER);var n=0;var priorPts=0L
        // Host the real long-press controls without starting a camera activity.
        val ui=ActivityScenario.launch(SettingsActivity::class.java)
        fun choose(label:String){ui.onActivity {activity->
            val button=android.widget.Button(activity);PreviewPair.install(button){owner};check(button.performLongClick())
        };onData(`is`(label)).inRoot(isDialog()).perform(click())}
        try {withSyntheticBeautySurface(ctx,input,BeautyCameraRoute.M3,settings,outputSize=out,onProcessor={owner=it},read={img ->
            val p=img.planes[0];fun red(x:Int,y:Int)=p.buffer[y*p.rowStride+x*p.pixelStride].toInt() and 255
            val id=(0..7).sumOf {if(red(it*10+4,9)>128) 1 shl it else 0};queue.add(Sample(img.timestamp,id,red(305,135),red(254,132),red(286,132)))
        }) {post ->
            fun pump(raw:Boolean=false):Long {val id=++n;post { c->c.drawColor(Color.rgb(128,128,128));val x=35+(id%8)*2
                c.drawBitmap(portrait,null,Rect(x,17,x+197,214),null);val paint=Paint()
                paint.color=Color.WHITE;val bx=250f+32*(id%2);c.drawRect(bx,80f,bx+12f,125f,paint)
                for(i in 0..7){paint.color=if(id and (1 shl i)!=0) Color.WHITE else Color.BLACK;c.drawRect(i*10f,0f,i*10f+9f,16f,paint)} }
                val v=requireNotNull(queue.poll(8,TimeUnit.SECONDS));assertEquals("lost, black or stale preview",id%256,v.marker)
                val (current,old)=if(id%2==0) v.left to v.right else v.right to v.left
                assertTrue("moving bar current/old $current/$old",current>210 && kotlin.math.abs(old-v.warm)<=4)
                if(raw) assertEquals("identity gray",128.0,v.warm.toDouble(),2.0) else assertTrue("skin stage temperature witness red=${v.warm}",v.warm>132);assertTrue(v.pts>priorPts);priorPts=v.pts;return v.pts
            }
            fun row(t:Long):LiveAb.Frame {val end=SystemClock.uptimeMillis()+3000
                while(LiveAb.latest?.pts!=t && SystemClock.uptimeMillis()<end)Thread.sleep(2)
                return requireNotNull(LiveAb.latest).also {f->assertEquals(t,f.pts);assertTrue(f.valid);assertEquals(input,f.input);assertEquals(out,f.output);assertEquals(settings,f.settings);assertSame(owner,f.run.owner.get());trace.appendLine(f.row())}
            }
            fun checkPath(f:LiveAb.Frame,m:LiveAb.Mode) {
                assertEquals(if(m==LiveAb.Mode.RAW) VideoBeauty.Levels(0f,0f,0f,0f) else VideoBeauty.levels(settings),f.drawnLevels)
                if(!m.allowMask){assertFalse(f.maskOn);assertEquals(-1L,f.maskSourcePts)}
                assertEquals(!m.skipLut,f.lutApplied);assertEquals(m,f.mode);assertEquals(f.pts,f.submittedPts);assertTrue(f.renderEnd>=f.latchNs)
                if(m.skipRt){assertEquals(0L,f.rtBegin);assertEquals(-1,f.rtTex)}else{assertTrue(f.rtBegin>=f.latchNs && f.rtEnd>=f.rtBegin && f.rtEnd<=f.renderEnd && f.rtTex>0)}
                if(m.skipLut){assertEquals(0L,f.lutBegin);assertEquals(-1,f.lutTex)}else{assertTrue(f.lutBegin>=maxOf(f.latchNs,f.rtEnd) && f.lutEnd>=f.lutBegin && f.lutEnd<=f.renderEnd && f.lutTex>0)}
                assertEquals(when{!m.skipLut->f.lutTex;!m.skipRt->f.rtTex;else->f.skinTex},f.finalTex)
                if(m.mute){assertFalse(f.maskOn||f.mtSubmit||f.trackerSubmit||f.warpGeometry);assertEquals(0,f.nativeFaces);assertEquals(-1L,f.faceMs);assertEquals(-1L,f.maskMs)}
            }
            pump();assertFalse(LiveAb.blocks(owner));val ladder=listOf(LiveAb.Mode.RAW,LiveAb.Mode.SKIN_NO_AI,LiveAb.Mode.RT_NO_AI,LiveAb.Mode.NO_AI,LiveAb.Mode.FACE_ONLY,LiveAb.Mode.FULL)
            val modes=ladder + ladder.asReversed().drop(1) + listOf(LiveAb.Mode.NO_RT,LiveAb.Mode.NO_LUT,LiveAb.Mode.SKIN,LiveAb.Mode.SEG_ONLY,LiveAb.Mode.RECENT,LiveAb.Mode.MATCHED,LiveAb.Mode.FULL)
            var prev=LiveAb.Mode.FULL;var gen=-1
            for(m in modes){choose(m.label);val rows=mutableListOf<LiveAb.Frame>();val lut0=MtRtPassthrough.kernelRenders
                repeat(16){val f=row(pump(m==LiveAb.Mode.RAW));checkPath(f,m);rows+=f;Thread.sleep(54)}
                assertEquals(if(m.skipLut) 0 else rows.size,MtRtPassthrough.kernelRenders-lut0)
                if(prev.mute!=m.mute || prev.allowMask!=m.allowMask){
                    assertTrue(rows.first().gen>gen);assertEquals(0,rows.first().faceWrite)
                    assertTrue("no stale data at policy switch",rows.none{(it.maskOn && it.maskSourcePts<rows.first().pts) || (it.nativeFaces>0 && it.faceSourcePts<rows.first().pts)})
                }
                if(!m.mute){assertTrue("$m MT was not fed",rows.any{it.mtSubmit});assertTrue("$m tracker was not fed",rows.any{it.trackerSubmit});assertTrue("$m actual face",rows.any{it.nativeFaces>0 && it.faceSourcePts>0});assertEquals("$m segmentation",m.allowMask,rows.any{it.segmentationRun});assertEquals("$m mask sampled with face",m.allowMask && m!=LiveAb.Mode.SEG_ONLY,rows.any{it.maskOn && it.nativeFaces>0})}
                gen=rows.last().gen;prev=m
            }
            choose("恢复默认（停止诊断）");val restored=row(pump());assertTrue(restored.restore);checkPath(restored,LiveAb.Mode.FULL);assertFalse(LiveAb.blocks(owner))
            pump();assertSame(restored,LiveAb.latest)
            LiveAb.select(owner,LiveAb.Mode.SKIN_NO_AI,400);checkPath(row(pump()),LiveAb.Mode.SKIN_NO_AI);Thread.sleep(430)
            val auto=row(pump());assertTrue(auto.restore);checkPath(auto,LiveAb.Mode.FULL);assertFalse(LiveAb.blocks(owner))
            LiveAb.select(owner,LiveAb.Mode.NO_AI);checkPath(row(pump()),LiveAb.Mode.NO_AI) // close while armed
        }
        assertFalse(LiveAb.blocks(owner));assertEquals(0,MtRtPassthrough.glErrors+MtRtPassthrough.kernelErrors);assertFalse(MtRtPassthrough.degraded)
        val observed=LiveAb.snapshot().filter{it.run.owner.get()===owner}
        val seen=observed.associateBy{it.pts}
        for(m in LiveAb.Mode.values()){
            val group=observed.filter{it.mode==m && !it.restore}
            if(!m.mute) {
                assertTrue("$m missing async run",group.any{it.mtSubmit && it.aiStartNs>0 && it.aiEndNs>=it.aiStartNs})
                assertEquals("$m mask provenance",m.allowMask && m!=LiveAb.Mode.SEG_ONLY,group.any{it.maskOn && seen[it.maskSourcePts]?.segmentationRun==true})
            }else assertTrue(group.all{it.aiStartNs==0L && it.aiEndNs==0L && it.faceSourcePts<0 && it.maskSourcePts<0})
        }
        val saved=File(ctx.cacheDir,"ab-fixture-export.tsv");LiveAb.saveTo(saved);val lines=saved.readLines()
        assertEquals(LiveAb.HEADER,lines.first());assertTrue(lines.drop(1).all{it.split('\t').size==LiveAb.HEADER.split('\t').size})
        }finally{ui.close();File(ctx.cacheDir,"ab-fixture.tsv").writeText(trace.toString());LiveAb.cancel();portrait.recycle()}
    }
}
