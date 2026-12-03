package com.wltechblog.teleprompter

import android.app.AlertDialog
import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Size
import android.widget.Toast
import java.io.File
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/** Debug, process-local. Commands are sampled once per latch on that processor's GL thread. */
internal object LiveAb {
    enum class Mode(val label: String, val skipRt: Boolean=false, val skipLut: Boolean=false, val mute: Boolean=false) {
        RAW("0　M3 同路原画", true, true, true),
        SKIN_NO_AI("1　项目基础美肤", true, true, true),
        RT_NO_AI("2　再加原生 RT（无脸）", skipLut=true, mute=true),
        NO_AI("3　再加原生 LUT", mute=true),
        FACE_ONLY("4　再加人脸（无蒙版）"), SEG_ONLY("5a　运行分割，不用蒙版"), FULL("5　使用项目蒙版（完整 M3）"),
        RECENT("5b　仅用 150ms 内的项目蒙版"), MATCHED("5c　源帧匹配蒙版（候选）"),
        NATIVE("5n　独立蒙版 → RT（消费待验）"),
        NO_RT("旧 B　仅旁路 RT", skipRt=true), NO_LUT("旧 C　仅旁路 LUT", skipLut=true),
        SKIN("旧 D　旁路 RT + LUT", true, true);

        val packed get() = this == MATCHED || this == NATIVE
        val allowMask get() = !mute && this != FACE_ONLY
    }
    class Run(owner:VideoBeautyProcessor,val mode:Mode,val id:Int,val expires:Long) { val ownerId=System.identityHashCode(owner);val owner=WeakReference(owner) }
    class Frame(val run:Run,val restore:Boolean,val pts:Long,val input:Size,val settings:BeautySettings,val latchNs:Long) {
        val mode get()=if(restore) Mode.FULL else run.mode
        var rtBegin=0L;var rtEnd=0L;var lutBegin=0L;var lutEnd=0L
        var skinTex=-1;var rtTex=-1;var lutTex=-1;var finalTex=-1
        var submittedPts=-1L;var renderEnd=0L;var output:Size?=null
        var gen=-1;var faceMs=-1L;var maskMs=-1L;var mtSubmit=false;var trackerSubmit=false
        var drawnLevels: VideoBeauty.Levels? = null
        @Volatile var packingNs=0L
        var nativeCleared=false;var nativeSubmitted=-1;var requireTexture:Boolean?=null;var requireData:Boolean?=null
        var guarded=false
        @Volatile var builtMaskId=0
        var eligiblePts=-1L; var eligibleGen=-1; var eligibleAgeMs=-1L
        var appliedId=0; var maskTex=0; var uploaded=false
        var sourceUv:FloatArray?=null;var appliedInverse:FloatArray?=null
        private fun affine(a:FloatArray?)=a?.let { "${it[0]},${it[4]},${it[12]},${it[1]},${it[5]},${it[13]}" } ?: "-"
        @Volatile var segmentationRun=false
        var warpGeometry=false;var lutApplied=false;var faceSourcePts=-1L;var maskSourcePts=-1L
        @Volatile var aiStartNs=0L; @Volatile var aiEndNs=0L
        var nativeFaces=-1;var faceWrite=-1;var maskOn=false
        val valid get()=submittedPts==pts && pts>0 && skinTex>0 && finalTex>0
        fun summary()="${if(restore) "恢复默认" else mode.label}：RT=${stage(rtBegin,rtTex)} LUT=${if(lutBegin!=0L && !lutApplied) "未采用" else stage(lutBegin,lutTex)} 蒙版=${if(maskOn) "有" else "无"} 原生脸数=$nativeFaces\n输入 $input → 预览 $output；输入时间戳 $pts ns"
        private fun stage(begin:Long,tex:Int)=when {begin==0L->"未调用";tex<=0->"失败";else->"已调用"}
        fun row()=listOf(run.id,mode.name,restore,run.ownerId,pts,latchNs,rtBegin,rtEnd,lutBegin,lutEnd,
            submittedPts,renderEnd,input,output,skinTex,rtTex,lutTex,finalTex,gen,faceWrite,nativeFaces,maskOn,faceMs,maskMs,mtSubmit,trackerSubmit,settings,lutApplied,faceSourcePts,maskSourcePts,aiStartNs,aiEndNs,warpGeometry,drawnLevels,segmentationRun,builtMaskId,eligiblePts,eligibleGen,eligibleAgeMs,appliedId,maskTex,uploaded,affine(sourceUv),affine(appliedInverse),packingNs,guarded,nativeCleared,nativeSubmitted,requireTexture,requireData).joinToString("\t")
    }
    private var serial=0
    @Volatile private var requested:Run?=null
    @Volatile private var gate:Run?=null // until an unmodified preview is submitted, or that processor closes
    private val active=ThreadLocal<Frame>()
    private val lastTrackingMode=ThreadLocal<Mode>()
    private val identityLevels=VideoBeauty.Levels(0f,0f,0f,0f)
    private val installedFaces=ThreadLocal<Int>()
    private val pendingFaceMs=ThreadLocal<Long>()
    private val installedFaceMs=ThreadLocal<Long>()
    // The capture uptime travels in Result; record its camera timestamp only when witnessed.
    private val sourceTimes=ThreadLocal<LinkedHashMap<Long,Long>>()
    // One job in flight per engine; detach in worker finally, even after a mode change.
    private val aiJobs=ConcurrentHashMap<Any,Frame>()
    private val rows=ArrayDeque<Frame>()
    @Volatile var latest:Frame?=null; private set
    private val exporter=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val saving=java.util.concurrent.atomic.AtomicBoolean()
    @Synchronized fun select(owner:VideoBeautyProcessor,mode:Mode,durationMs:Long=25_000) {
        require(owner.isM3Preview);val r=Run(owner,mode,++serial,SystemClock.uptimeMillis()+durationMs.coerceIn(1,25_000));gate=r;requested=r
    }
    @Synchronized fun cancel() { requested=null }
    @Synchronized fun detach(owner:VideoBeautyProcessor) {
        // Surface completion and GL-thread shutdown can precede a posted cleanup callback.
        if(gate?.owner?.get()===owner){requested=null;gate=null}
    }
    fun blocks(owner:VideoBeautyProcessor?)=owner!=null && gate?.owner?.get()===owner
    /** True only on a tracking policy boundary: invalidate any in-flight tracking generations. */
    fun begin(owner:VideoBeautyProcessor,pts:Long,input:Size,settings:BeautySettings):Boolean {
        if(gate==null)return false
        val g:Run; val restore:Boolean
        synchronized(this){g=gate?:return false;if(g.owner.get()!==owner)return false
            restore=requested!==g || SystemClock.uptimeMillis()>=g.expires}
        val f=Frame(g,restore,pts,input,settings,System.nanoTime());active.set(f);f.nativeFaces=installedFaces.get()?:-1
        val prev=lastTrackingMode.get() ?: Mode.FULL
        lastTrackingMode.set(f.mode)
        return prev.mute != f.mode.mute || prev.allowMask != f.mode.allowMask ||
            prev.packed != f.mode.packed
    }
    fun drawingLevels(configured: VideoBeauty.Levels?) = if(active.get()?.mode==Mode.RAW) identityLevels else configured
    fun drew(levels: VideoBeauty.Levels?) {active.get()?.drawnLevels=levels}
    fun skipMask()=active.get()?.mode?.allowMask==false
    fun skipJobMask(engine:Any)=aiJobs[engine]?.mode?.allowMask==false
    fun mute()=active.get()?.mode?.mute==true
    fun skipRt()=active.get()?.mode?.skipRt==true
    fun skipLut()=active.get()?.mode?.skipLut==true
    fun rtStart(){active.get()?.rtBegin=System.nanoTime()}
    fun rtDone(tex:Int){active.get()?.let { it.rtEnd=System.nanoTime();it.rtTex=tex }}
    fun lutStart(){active.get()?.lutBegin=System.nanoTime()}
    fun lutDone(tex:Int){active.get()?.let { it.lutEnd=System.nanoTime();it.lutTex=tex }}
    fun lutApplied(){active.get()?.lutApplied=true}
    fun aiQueued(engine:Any,ms:Long,uv:FloatArray){active.get()?.let { f ->
        val times=sourceTimes.get()?:LinkedHashMap<Long,Long>().also {sourceTimes.set(it)}
        f.sourceUv=uv;f.mtSubmit=true;times[ms]=f.pts;if(times.size>64)times.remove(times.keys.first());aiJobs[engine]=f
    }}
    fun aiStart(engine:Any,segment:Boolean){aiJobs[engine]?.let {it.segmentationRun=segment;it.aiStartNs=System.nanoTime()}}
    fun aiEnd(engine:Any){aiJobs[engine]?.aiEndNs=System.nanoTime()}
    // Explicit legacy diagnostics keep their original gray mask for A/B comparisons.
    fun matchMaskJob(engine: Any): Boolean = aiJobs[engine]?.let { it.restore || it.mode.packed } ?: true
    fun packed(engine: Any, ns: Long) { aiJobs[engine]?.packingNs = ns }
    fun guarded(on: Boolean) { active.get()?.guarded = on }
    fun nativeMask() = active.get()?.mode == Mode.NATIVE
    fun nativeWrite(id:Int){active.get()?.let { if(id==0) it.nativeCleared=true; it.nativeSubmitted=id }}
    fun nativeRequire(texture:Boolean,data:Boolean){active.get()?.let {it.requireTexture=texture;it.requireData=data}}
    fun built(engine:Any,bitmap:android.graphics.Bitmap){aiJobs[engine]?.builtMaskId=System.identityHashCode(bitmap)}
    // Gate only selection for the shader. Worker scheduling, result publication and claiming remain unchanged.
    fun sampleEligible(now:Long,sourceMs:Long,generation:Int):Boolean {
        val f=active.get() ?: return true
        f.eligiblePts=sourceTimes.get()?.get(sourceMs) ?: -1; f.eligibleGen=generation; f.eligibleAgeMs=now-sourceMs
        return when(f.mode){Mode.SEG_ONLY->false; Mode.RECENT->f.eligibleAgeMs in 0L..150L; else->true}
    }
    fun sampled(bitmap:android.graphics.Bitmap,tex:Int,changed:Boolean,inverse:FloatArray){active.get()?.let {
        it.maskOn=true;it.appliedId=System.identityHashCode(bitmap);it.maskTex=tex;it.uploaded=changed;it.appliedInverse=inverse.copyOf()
    }}
    fun aiDone(engine:Any){aiJobs.remove(engine)}
    fun textures(skin:Int,out:Int){active.get()?.let {it.skinTex=skin;it.finalTex=out}}
    fun pendingFace(ms:Long){pendingFaceMs.set(ms)}
    fun faces(count:Int){installedFaceMs.set(pendingFaceMs.get());installedFaces.set(count);active.get()?.let{it.faceWrite=count;it.nativeFaces=count}}
    fun mask(on:Boolean){active.get()?.maskOn=on}
    fun preview(pts:Long,size:Size,gen:Int,maskMs:Long){active.get()?.let {
        it.renderEnd=System.nanoTime();it.submittedPts=pts;it.output=size;it.gen=gen;it.faceMs=installedFaceMs.get()?:-1;it.maskMs=if(it.maskOn) maskMs else -1
        it.faceSourcePts=sourceTimes.get()?.get(it.faceMs)?:-1;it.maskSourcePts=sourceTimes.get()?.get(it.maskMs)?:-1
    }}
    fun trackerQueued(){active.get()?.trackerSubmit=true}
    fun warp(usingGeometry:Boolean){active.get()?.warpGeometry=usingGeometry}
    fun finish(){val f=active.get()?:return;active.remove();synchronized(this){
        if(rows.size>=4096)rows.removeFirst();rows.addLast(f)
        if(f.restore && f.valid && gate===f.run && (requested==null || requested===f.run && SystemClock.uptimeMillis()>=f.run.expires)){
            requested=null;gate=null
        }
        latest=f
    }}
    @Synchronized fun snapshot()=rows.toList()
    fun menu(ctx:Context,owner:VideoBeautyProcessor,current:()->VideoBeautyProcessor?,single:()->Unit){
        val options=Mode.values().map{it.label}+listOf("恢复默认（停止诊断）","查看／保存最近数值","原有单帧图诊断（另行确认）")
        AlertDialog.Builder(ctx).setTitle("M3 逐层对照 · 每档 25 秒 · 不采图").setItems(options.toTypedArray()){_,i->
            if(current()!==owner)return@setItems
            when(i){
                in Mode.values().indices->{val m=Mode.values()[i];PreviewPair.disarmSingle();select(owner,m);toast(ctx,"已请求 ${m.label}；25 秒后恢复")}
                Mode.values().size->{cancel();toast(ctx,"下一预览帧恢复默认")}
                Mode.values().size+1->{val last=latest;val groups=snapshot().filter{!it.restore}.groupBy{it.run.id}.values.toList().takeLast(8)
                    val counts=groups.joinToString("\n"){g->"#${g.first().run.id} ${g.first().mode.label}：预览 ${g.count{it.valid}}，RT ${g.count{it.rtBegin!=0L}}，LUT ${g.count{it.lutApplied}}，有脸 ${g.count{it.nativeFaces>0}}，分割 ${g.count{it.segmentationRun}}，可用 ${g.count{it.eligibleGen>=0}}，采样 ${g.count{it.maskOn}}"}
                    AlertDialog.Builder(ctx).setTitle("最近实际路径（帧数）")
                    .setMessage((last?.summary()?:"尚无记录")+"\n\n"+counts+"\n最近最多 4096 帧，仅时间、路径和参数。未保存图片。")
                    .setNegativeButton("关闭",null).setPositiveButton("保存本机数值"){_,_->export(ctx)}.show()}
                else->if(!blocks(owner))single() else toast(ctx,"请先恢复默认再取单帧")
            }
        }.setNegativeButton("取消",null).show()
    }
    private fun toast(ctx:Context,msg:String)=Toast.makeText(ctx,msg,Toast.LENGTH_SHORT).show()
    private fun export(ctx:Context){if(!saving.compareAndSet(false,true))return;val app=ctx.applicationContext
        exporter.execute {val message=try {
            val count=saveTo(File(app.cacheDir,"m3-live-ab.tsv"));"${count} 帧数值已覆盖保存到 cache/m3-live-ab.tsv"
        }catch(e:Exception){"数值保存失败"}finally{saving.set(false)};android.os.Handler(android.os.Looper.getMainLooper()).post{toast(app,message)} }
    }
    internal fun saveTo(target:File):Int {
        val data=snapshot(); val file=AtomicFile(target); val stream=file.startWrite()
        try {
            val w=stream.bufferedWriter(); w.appendLine(HEADER)
            data.forEach { w.appendLine(it.row()) }; w.flush(); file.finishWrite(stream)
        } catch(t:Throwable){file.failWrite(stream);throw t}
        return data.size
    }
    const val HEADER="run\tmode\trestore\towner\tinputPtsNs\tappAfterLatchNs\trtStartNs\trtEndNs\tlutStartNs\tlutEndNs\tpreviewSubmitPtsNs\tappAfterPreviewNs\tinputSize\toutputSize\tskinTex\trtReturnTex\tlutReturnTex\tfinalTex\tgeneration\tfaceWrite\tnativeFaces\tmaskOn\tfaceSourceUptimeMs\tmaskSourceUptimeMs\tmtSubmit\ttrackerSubmit\tsettings\tlutApplied\tfaceSourcePtsNs\tmaskSourcePtsNs\taiRunStartNs\taiRunEndNs\twarpGeometry\tdrawnSkinLevels\tsegmentationRun\tbuiltBitmapId\teligibleSourcePtsNs\teligibleGeneration\teligibleAgeMs\tsampledBitmapId\tshaderMaskTex\tmaskUploaded\tdetectorUv2x3\tshaderInverse2x3\tpackingNs\tguardUniformOn\tnativeCleared\tnativeSubmitted\trequireTexture\trequireData"
}
