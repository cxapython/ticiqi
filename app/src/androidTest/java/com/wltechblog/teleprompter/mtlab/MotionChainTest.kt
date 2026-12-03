package com.wltechblog.teleprompter.mtlab

import android.graphics.*
import android.opengl.EGL14
import android.opengl.GLES20.*
import android.opengl.GLUtils
import android.os.SystemClock
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.*

/** Generated source and bundled test portrait only. All pixel arrays are transient. */
class MotionChainTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val w = 352; private val h = 224
    private val settings = BeautySettings(skin=60,brighten=50)
    private val portrait by lazy { InstrumentationRegistry.getInstrumentation().context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream) }
    // Duplicate moving content 11 (new buffer/time), omit content 13. Pause/step/sweep in both directions.
    private val ids = (1..48).flatMap { when(it) {11 -> listOf(it,it); 13 -> emptyList(); else -> listOf(it)} }
    private fun left(id: Int) = when(id % 16) { in 0..5 -> 8; in 6..9 -> 176; else -> 8 + (15-id%16)*28 }
    private fun image(id: Int, face: Boolean): Bitmap = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b); c.drawColor(if(face) Color.rgb(192,151,130) else Color.rgb(182,182,182)); val p=Paint(); val x=left(id)
        if(face) c.drawBitmap(portrait,null,Rect(x,28,x+160,188),p)
        else { p.color=Color.BLACK;c.drawRect(x+12f,54f,x+126f,171f,p);p.color=Color.WHITE;c.drawRect(x+30f,66f,x+47f,161f,p) }
        for (i in 0..6) {p.color=if(id and (1 shl i)!=0) Color.WHITE else Color.BLACK;c.drawRect(i*10f,0f,i*10f+9f,10f,p)}
    }
    private fun lum(color:Int)=(77*Color.red(color)+150*Color.green(color)+29*Color.blue(color))/256.0
    private fun gray(b:Bitmap)=IntArray(w*h).also {b.getPixels(it,0,w,0,0,w,h); for(i in it.indices) it[i]=lum(it[i]).roundToInt() }
    private fun gray(buf:ByteBuffer,stride:Int,step:Int,height:Int=h)=IntArray(w*h) { i ->
        val k=((2*(i/w)+1)*height/(2*h))*stride+i%w*step
        (77*(buf[k].toInt() and 255)+150*(buf[k+1].toInt() and 255)+29*(buf[k+2].toInt() and 255)+128)/256
    }
    private val csv=StringBuilder("face,route,frame,content,logical_ns,surface_ns,marker,old_samples,old_projection,old_abs,current_projection,face_count,face_packets,mask_uploads,rt_tex,lut_tex\n")
    private fun measure(face:Boolean,route:String,n:Int,t:Long,a:IntArray,prev:IntArray,cur:IntArray) {
        val id=ids[n];val marker=(0..6).sumOf { if(a[4*w+it*10+4]>128) 1 shl it else 0 }
        if(marker!=id) android.util.Log.e("MotionCal","$route $n range=${a.minOrNull()}..${a.maxOrNull()} anchors=${listOf(4,20,110,h-5).map { y -> listOf(4,14,44,w-5).map { x -> a[y*w+x] } }}")
        assertEquals("$route $n marker",id,marker)
        val bg=cur[90*w+w-2]; val ref=(60..157 step 2).map {a[it*w+w-2]}.average()
        var oldN=0; var dot=0.0; var norm=0.0; var mae=0.0; var currDot=0.0; var currNorm=0.0
        // Guard 14px on the newly vacated side to exclude current spatial filter taps.
        for(y in 40..177 step 2) for(x in 4 until w-4 step 2) {
            val k=y*w+x; val d=prev[k]-bg; val e=cur[k]-bg
            if(abs(d)>18 && x !in (if(face) left(id)-14..left(id)+173 else left(id)-2..left(id)+140) && e==0) {
                oldN++; dot+=(a[k]-ref)*d; norm+=d*d; mae+=abs(a[k]-ref)
            }
            if(abs(e)>18){currDot+=(a[k]-ref)*e;currNorm+=e*e}
        }
        val proj=if(norm>0)dot/norm else 0.0;val current=currDot/currNorm
        csv.appendLine(listOf(face,route,n,id,(n + if(id>=14) 1 else 0)*33333333L,t,marker,oldN,proj,mae/max(1,oldN),current,MtRtPassthrough.lastFaceCount,MtRtPassthrough.faceInjects,MtRtPassthrough.maskInjects,MtRtPassthrough.debugEngineResult,MtRtPassthrough.debugKernelResult).joinToString(","))
        assertTrue("$route $n lost current pattern: $current",current>0.75)
        if (face && oldN>0 && route!="blend20") assertTrue("$route $n old template projection=$proj",abs(proj)<0.08)
        if (route=="blend20" && oldN>0) assertEquals(0.20,proj,0.02)
        if(!face && route!="blend20") {assertTrue("$route $n old=$proj",abs(proj)<0.03); assertTrue("$route $n current=$current",current>0.95)}
    }
    private fun save(name:String)= File(ctx.cacheDir,"motion-$name.csv").writeText(csv.toString())
    @Test fun successiveFbos() {
        val thread=Thread.currentThread();val oldName=thread.name;thread.name="GLThread-motion"
        val (d,c,s)=createEgl(w,h);val pass=MtRtPassthrough();MtRtPassthrough.reset()
        val refs=listOf(MotionSkinOnly(w,h,true),MotionSkinOnly(w,h,false))
        val tex=IntArray(1);val fbo=IntArray(1);val buf=ByteBuffer.allocateDirect(w*h*4)
        fun read(f:Int):IntArray {val saved=IntArray(1);glGetIntegerv(GL_FRAMEBUFFER_BINDING,saved,0);glBindFramebuffer(GL_FRAMEBUFFER,f)
            try {check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,buf);check(glGetError()==GL_NO_ERROR);return gray(buf,w*4,4)} finally {glBindFramebuffer(GL_FRAMEBUFFER,saved[0])} }
        try {
            pass.init(ctx,w,h);pass.updateBeauty(settings);glGenTextures(1,tex,0);glGenFramebuffers(1,fbo,0)
            for(face in listOf(false,true)) {var prev:IntArray?=null
                for((n,id) in ids.withIndex()) {val b=image(id,face);val cur=gray(b);val prior=prev?:cur;prev=cur
                    glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,tex[0]);if(n==0 && !face) GLUtils.texImage2D(GL_TEXTURE_2D,0,b,0)
                    else GLUtils.texSubImage2D(GL_TEXTURE_2D,0,0,0,b)
                    b.recycle()
                    for(p in listOf(GL_TEXTURE_MIN_FILTER,GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D,p,GL_LINEAR)
                    for(p in listOf(GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D,p,GL_CLAMP_TO_EDGE)
                    glBindFramebuffer(GL_FRAMEBUFFER,fbo[0]);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,tex[0],0)
                    measure(face,"raw",n,0,read(fbo[0]),prior,cur)
                    measure(face,"blend20",n,0,IntArray(cur.size){(cur[it]*4+prior[it]+2)/5}.also {cur.copyInto(it,0,0,w*10)},prior,cur)
                    for(ref in refs) {ref.draw(tex[0],settings);measure(face,if(ref.legacy) "8123c7a" else "skinOnly",n,0,read(0),prior,cur)}
                    val keys=mutableListOf<String>();pass.renderFrame2D(tex[0]){key,f->keys+=key;measure(face,key,n,0,read(f),prior,cur)};assertEquals(listOf("skin","rt","lut"),keys)
                }
            }
            assertEquals(ids.size*2,MtRtPassthrough.kernelRenders);assertFalse(MtRtPassthrough.degraded); assertEquals(0,MtRtPassthrough.glErrors+MtRtPassthrough.kernelErrors)
        } finally {save("fbo");refs.forEach { it.close() };glDeleteFramebuffers(1,fbo,0);glDeleteTextures(1,tex,0);pass.release();EGL14.eglMakeCurrent(d,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);EGL14.eglDestroySurface(d,s);EGL14.eglDestroyContext(d,c);EGL14.eglTerminate(d);thread.name=oldName;portrait.recycle()}
    }
    @Test fun successivePreviewTargets() {
        // Standalone current GPU/CameraX path can also be examined independently. On API 30
        // SwiftShader it returned black; fail its marker check rather than count a false negative.
        val routes=if(InstrumentationRegistry.getArguments().getString("motionGpuSurface")=="true")
            listOf(BeautyCameraRoute.GPU) else listOf(BeautyCameraRoute.DIRECT,BeautyCameraRoute.M3)
        try {for(route in routes) for(height in if(route==BeautyCameraRoute.M3) listOf(h,320) else listOf(h)) for(face in listOf(false,true)) {
            MtRtPassthrough.reset();val queue=ArrayBlockingQueue<Pair<Long,IntArray>>(4)
            withSyntheticBeautySurface(ctx,Size(w,h),route,settings,outputSize=Size(w,height),read={img->val p=img.planes[0];queue.add(img.timestamp to gray(p.buffer,p.rowStride,p.pixelStride,height))}) {post ->
                var prev:IntArray?=null;var time=-1L;var found=false
                for((n,id) in ids.withIndex()){
                    if(n>0 && id>ids[n-1]+1) SystemClock.sleep(33) // Omitted producer tick; no intermediate post.
                    val b=image(id,face);val cur=gray(b);post {it.drawBitmap(b,null,Rect(0,0,w,h),null)};b.recycle()
                    val (t,out)=requireNotNull(queue.poll(8,TimeUnit.SECONDS));assertTrue("$t after $time",t>time);time=t
                    measure(face,if(height==h) route.name else "M3-tall",n,t,out,prev?:cur,cur);prev=cur;found=found||MtRtPassthrough.lastFaceCount>0
                    // Keep the real worker running across both transitions and stationary holds.
                    if(route==BeautyCameraRoute.M3) SystemClock.sleep(if(n<5) 130 else 38)
                }
                if(route==BeautyCameraRoute.M3){assertEquals(ids.size,MtRtPassthrough.kernelRenders);assertFalse(MtRtPassthrough.degraded);assertEquals(0,MtRtPassthrough.glErrors+MtRtPassthrough.kernelErrors);assertTrue(MtRtPassthrough.faceInjects>0);if(face) {assertTrue("actual face not injected",found);assertTrue("actual mask not uploaded",MtRtPassthrough.maskInjects>0)}}
            }
        }} finally {save("surface");portrait.recycle()}
    }
}
