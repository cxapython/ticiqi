package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
import android.opengl.GLES20.*
import android.opengl.GLUtils
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.meitu.core.MTRtEffectRender
import com.wltechblog.teleprompter.BeautySettings
import kotlin.math.abs
import java.nio.ByteBuffer

/** Diagnostic promotion gate. Same detected fixture face, settings, texture and EGL context.
 * Read the framebuffer corresponding to the actual RT return value, *before* the LUT.
 * Counterfactual slot values are the only variable. Does not need a handset or camera. */
internal fun verifyNativeConsumer(pass: MtRtPassthrough, portrait: Bitmap) {
    val w = portrait.width; val h = portrait.height
    val engine = MtRtPassthrough::class.java.getDeclaredField("render").run {
        isAccessible = true; get(pass) as MTRtEffectRender
    }
    val slot = NativeMaskSlot { id,x,y -> writeSkinSlot(engine,id,x,y) }
    val ids = IntArray(4); glGenTextures(ids.size, ids, 0)
    fun read(fbo:Int):ByteArray {
        glBindFramebuffer(GL_FRAMEBUFFER,fbo); check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE)
        val b=ByteBuffer.allocateDirect(w*h*4); glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,b)
        return ByteArray(b.capacity()).also { b.get(it) }
    }
    try {
        glActiveTexture(GL_TEXTURE0)
        for ((i,tex) in ids.withIndex()) {
            glBindTexture(GL_TEXTURE_2D,tex)
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
            if(i==0) GLUtils.texImage2D(GL_TEXTURE_2D,0,portrait,0) else {
                val b=ByteBuffer.allocateDirect(w*h*4)
                repeat(h){for(x in 0 until w){val v=if(i==2 && x<w/2 || i==3 && x>=w/2) 255 else 0
                    b.put(v.toByte()).put(v.toByte()).put(v.toByte()).put(255.toByte())}}
                b.flip();glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,w,h,0,GL_RGBA,GL_UNSIGNED_BYTE,b)
            }
        }
        pass.updateSkinMask(null); pass.updateBeauty(BeautySettings(skin=60,brighten=50))
        var stageA:ByteArray?=null
        fun frame(id:Int):ByteArray {
            var rt:ByteArray?=null;var lut=false
            pass.renderFrame2D(ids[0]) { stage,fbo -> when(stage){
                "skin"->{val color=read(fbo);check(stageA?.contentEquals(color)!=false){"Stage A changed"};stageA=color
                    slot.frame(true,w,h){id}}
                "rt"->rt=read(fbo); "lut"->lut=true
            } };check(lut && glGetError()==GL_NO_ERROR);return checkNotNull(rt)
        }
        // Warm the native face state. Black is an actual texture; zero tests the fallback branch.
        repeat(4){frame(0)};val empty=frame(0);val black=frame(ids[1]);val left=frame(ids[2]);val right=frame(ids[3]);val repeatLeft=frame(ids[2]);val clear=frame(0)
        fun mae(a:ByteArray,b:ByteArray,half:Int):Double {
            var sum=0L;var n=0;for(y in 0 until h)for(x in half*w/2 until (half+1)*w/2)for(c in 0..2){
                val p=4*(y*w+x)+c;sum+=abs((a[p].toInt() and 255)-(b[p].toInt() and 255));n++};return sum.toDouble()/n
        }
        val l=mae(left,black,0);val r=mae(right,black,1);val spillL=mae(left,black,1);val spillR=mae(right,black,0)
        val drift=(0..1).maxOf { maxOf(mae(left,repeatLeft,it),mae(empty,clear,it)) }
        val values="requireTexture=${engine.getRtEffectDataRequire(MTRtEffectRender.EffectDataRequireType.EffectRequire_SkinSegmentTexture.ordinal)} requireData=${MtRtPassthrough.requireSkinMask} left=$l right=$r outside=$spillL/$spillR repeatOrClearDrift=$drift"
        InstrumentationRegistry.getInstrumentation().sendStatus(0,Bundle().apply {putString("nativeConsumer",values)})
        check(minOf(l-spillL,r-spillR)>maxOf(0.1,3*drift)){"No reproducible spatial Stage B response: $values"}
    } finally { slot.frame(false,w,h){0};glDeleteTextures(ids.size,ids,0) }
}
