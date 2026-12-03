package com.wltechblog.teleprompter.mtlab

import android.graphics.*
import android.os.SystemClock
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Replays the same hold/jump/turn surrogate in every group. No physical camera or stored pixels. */
class MaskMotionSplitTest {
    private data class Sample(val pts:Long,val marker:Int,val background:Int,val left:IntArray,val right:IntArray)
    @Test fun compareConsumersOnRepeatedMotion() {
        val inst=InstrumentationRegistry.getInstrumentation();val ctx=inst.targetContext
        val image=inst.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)
        val q=ArrayBlockingQueue<Sample>(4);val size=Size(320,224);lateinit var owner:VideoBeautyProcessor
        val settings=BeautySettings(skin=60,brighten=50,eyes=12)
        val native=InstrumentationRegistry.getArguments().getString("nativeChain")=="true"
        val candidate=if(native) LiveAb.Mode.NATIVE else LiveAb.Mode.MATCHED
        val baseline=if(native) LiveAb.Mode.MATCHED else LiveAb.Mode.FULL
        val perspective=InstrumentationRegistry.getArguments().getString("turn")=="true"
        val wrongSide=HashMap<LiveAb.Mode,MutableList<Double>>()
        val stable=HashMap<Pair<LiveAb.Mode,Boolean>,MutableList<IntArray>>()
        val points=StringBuilder("run\tmode\tphase\tpts\tsourcePhase\tageMs\teligible\tmask\tupload\toldMeanAbs\toldMaxAbs\toldOver3\tcurrentRange\n")
        var serial=0;var lastPts=0L;val phases=HashMap<Long,Int>();val rows=mutableListOf<LiveAb.Frame>()
        MtRtPassthrough.reset();LiveAb.cancel()
        try {withSyntheticBeautySurface(ctx,size,BeautyCameraRoute.M3,settings,onProcessor={owner=it},read={img->
            val p=img.planes[0];fun red(x:Int,y:Int)=p.buffer[y*p.rowStride+x*p.pixelStride].toInt() and 255
            fun roi(x:Int)=IntArray(160){red(x+(it%10)*8,54+(it/10)*7)}
            q.add(Sample(img.timestamp,(0..7).sumOf{if(red(it*8+3,6)>128) 1 shl it else 0},red(310,211),roi(41),roi(201)))
        }) {post->
            val modes=listOf(LiveAb.Mode.FACE_ONLY,LiveAb.Mode.SEG_ONLY,LiveAb.Mode.FULL,LiveAb.Mode.RECENT,
                candidate,baseline,candidate,LiveAb.Mode.SEG_ONLY,LiveAb.Mode.FACE_ONLY)
            for(mode in modes){LiveAb.select(owner,mode)
                repeat(48){phase->val id=++serial;val right=phase%24>=12;val x=if(right)164 else 4
                    post{c->c.drawColor(Color.rgb(158,158,158)); c.save()
                        // Rotate a flat portrait about its inner edge: 2 rapidly foreshortened and
                        // skewed transition frames, then the held pose. Old ROI is now entirely bare.
                        if(perspective && phase%12<2){val side=if(right)1f else -1f;val pivot=if(right)164f else 156f
                            c.translate(pivot,110f);c.skew(0f,side*(if(phase%12==0)0.13f else 0.06f));c.scale(if(phase%12==0)0.66f else 0.84f,1f);c.translate(-pivot,-110f)}
                        if(right) c.scale(-1f,1f,x+76f,110f)
                        c.drawBitmap(image,null,Rect(x,30,x+152,191),null);c.restore()
                        val paint=Paint();for(i in 0..7){paint.color=if(id and (1 shl i)!=0) Color.WHITE else Color.BLACK;c.drawRect(i*8f,0f,i*8f+7,12f,paint)} }
                    val v=requireNotNull(q.poll(6,TimeUnit.SECONDS));assertEquals(id%256,v.marker);assertTrue(v.pts>lastPts);lastPts=v.pts
                    val end=SystemClock.uptimeMillis()+2000;while(LiveAb.latest?.pts!=v.pts && SystemClock.uptimeMillis()<end)Thread.sleep(2)
                    val f=requireNotNull(LiveAb.latest);assertEquals(v.pts,f.pts);assertTrue(f.valid && !f.restore && f.rtTex>0 && f.lutApplied);assertEquals(mode,f.mode)
                    rows+=f;phases[v.pts]=phase;val old=if(right)v.left else v.right;val cur=if(right)v.right else v.left
                    val d=old.map{abs(it-v.background)};val range=cur.max()-cur.min();assertTrue("black or missing current face",range>60 && v.background in 145..172)
                    // Only stationary pixels with a same-pose sourced mask, after the jump has settled.
                    val sourcePhase=phases[f.maskSourcePts]
                    if(f.maskOn && sourcePhase!=null && (sourcePhase%24>=12)!=right)
                        wrongSide.getOrPut(mode){mutableListOf()}.add(d.average())
                    if(mode==LiveAb.Mode.NATIVE){
                        assertTrue("native slot not cleared",f.nativeCleared)
                        assertEquals(f.maskOn,f.nativeSubmitted>0)
                        if(f.maskOn)assertTrue("packed/color/RT mask aliased",f.nativeSubmitted!=f.maskTex && f.nativeSubmitted!=f.skinTex)
                        assertTrue("native old footprint",d.max()<=3)
                    }
                    if(mode==LiveAb.Mode.SEG_ONLY || mode==LiveAb.Mode.FACE_ONLY) assertTrue("unexpected old footprint without mask",d.max()<=3)
                    if(f.maskOn && phase%12>=7 && sourcePhase!=null && (sourcePhase%24>=12)==right)
                        stable.getOrPut(mode to right){mutableListOf()}.add(cur)
                    points.appendLine(listOf(f.run.id,mode,phase,v.pts,phases[f.eligiblePts]?:-1,f.eligibleAgeMs,f.eligiblePts,f.maskOn,f.uploaded,d.average(),d.max(),d.count{it>3},range).joinToString("\t"))
                    if(mode==LiveAb.Mode.SEG_ONLY || mode==LiveAb.Mode.FACE_ONLY)assertFalse(f.maskOn)
                    if(mode==LiveAb.Mode.RECENT && f.maskOn)assertTrue(f.eligibleAgeMs in 0L..150L)
                    Thread.sleep(48)
                }
            }
        }
        val byPts=rows.associateBy{it.pts};for(group in rows.groupBy{it.run.id}.values){val mode=group.first().mode
            assertTrue(group.any{it.nativeFaces>0});assertEquals(mode!=LiveAb.Mode.FACE_ONLY,group.any{it.builtMaskId!=0})
            assertEquals(mode!=LiveAb.Mode.FACE_ONLY,group.any{it.eligiblePts>0});assertEquals(mode in listOf(LiveAb.Mode.FULL,LiveAb.Mode.RECENT,LiveAb.Mode.MATCHED,LiveAb.Mode.NATIVE),group.any{it.maskOn})
            if(mode==LiveAb.Mode.RECENT)assertTrue(group.any{it.eligibleAgeMs>150 && !it.maskOn})
            for(f in group.filter{it.eligiblePts>0}){val src=byPts.getValue(f.eligiblePts);assertTrue(src.segmentationRun && src.builtMaskId!=0 && src.gen==f.eligibleGen && f.gen==src.gen && src.pts<f.pts)
                if(f.maskOn){assertEquals(mode==LiveAb.Mode.MATCHED,f.guarded);assertEquals(mode.packed,src.packingNs>0);assertEquals(f.eligiblePts,f.maskSourcePts);assertEquals(src.builtMaskId,f.appliedId);assertTrue(f.maskTex>0)
                    val product=FloatArray(16);android.opengl.Matrix.multiplyMM(product,0,requireNotNull(f.appliedInverse),0,requireNotNull(src.sourceUv),0)
                    for(i in 0..15)assertEquals(if(i%5==0)1f else 0f,product[i],0.0001f)
                }
            }
        }
        val unguarded=wrongSide.getValue(LiveAb.Mode.FULL);val guarded=wrongSide.getValue(LiveAb.Mode.MATCHED)
        assertTrue("no repeatable wrong-side samples",unguarded.size>=2 && guarded.size>=2)
        assertTrue("did not reproduce old contour",unguarded.average()>3.0)
        assertTrue("guard did not suppress old contour: ${guarded.average()} vs ${unguarded.average()}",guarded.average()<unguarded.average()/2)
        if(native)assertTrue("no stale native challenge",wrongSide.getValue(candidate).size>=2)
        val stat=StringBuilder("right\tfullFrames\tguardFrames\tstationaryMAE\n")
        for(right in listOf(false,true)){val full=stable.getValue(baseline to right);val guard=stable.getValue(candidate to right)
            fun median(a:List<IntArray>,i:Int)=a.map{it[i]}.sorted()[a.size/2]
            val mae=(0 until 160).map{abs(median(full,it)-median(guard,it))}.average()
            stat.appendLine("$right\t${full.size}\t${guard.size}\t$mae");assertTrue("static changed: MAE=$mae",mae<2.0)
        };File(ctx.cacheDir,"mask-static.tsv").writeText(stat.toString()); assertFalse(MtRtPassthrough.degraded);assertEquals(0,MtRtPassthrough.glErrors+MtRtPassthrough.kernelErrors)
        }finally{LiveAb.cancel();image.recycle();File(ctx.cacheDir,"mask-motion.tsv").writeText(points.toString());LiveAb.saveTo(File(ctx.cacheDir,"mask-events.tsv"))}
    }
}
