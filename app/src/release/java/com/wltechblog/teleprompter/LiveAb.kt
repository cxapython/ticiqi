package com.wltechblog.teleprompter
import android.util.Size
/** Type checking only. Every call site is guarded by the release compile-time false constant. */
@Suppress("UNUSED_PARAMETER")
internal object LiveAb {
    fun begin(owner:VideoBeautyProcessor,pts:Long,input:Size,settings:BeautySettings)=false
    fun detach(owner:VideoBeautyProcessor){};fun blocks(owner:VideoBeautyProcessor?)=false
    fun drawingLevels(configured:VideoBeauty.Levels?)=configured;fun drew(levels:VideoBeauty.Levels?){}
    fun nativeMask()=false
    fun skipMask()=false;fun skipJobMask(engine:Any)=false
    fun mute()=false;fun skipRt()=false;fun skipLut()=false
    fun rtStart(){};fun rtDone(tex:Int){};fun lutStart(){};fun lutDone(tex:Int){}
    fun aiQueued(engine:Any,ms:Long,uv:FloatArray){};fun aiStart(engine:Any,segment:Boolean){};fun aiEnd(engine:Any){};fun aiDone(engine:Any){};fun lutApplied(){}
    fun textures(skin:Int,out:Int){};fun pendingFace(ms:Long){};fun faces(count:Int){};fun mask(on:Boolean){}
    fun matchMaskJob(engine: Any) = true
    fun packed(engine: Any, ns: Long) {}
    fun guarded(on: Boolean) {}
    fun built(engine:Any,bitmap:android.graphics.Bitmap){};fun sampleEligible(now:Long,sourceMs:Long,generation:Int)=true
    fun sampled(bitmap:android.graphics.Bitmap,tex:Int,changed:Boolean,inverse:FloatArray){}
    fun preview(pts:Long,size:Size,gen:Int,maskMs:Long){};fun trackerQueued(){};fun warp(usingGeometry:Boolean){};fun finish(){}
}
