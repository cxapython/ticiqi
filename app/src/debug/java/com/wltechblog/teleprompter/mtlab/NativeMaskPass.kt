package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
import android.opengl.GLES20.*
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.Matrix
import com.meitu.core.MTRtEffectRender
import com.wltechblog.teleprompter.LiveAb
import com.wltechblog.teleprompter.MtSkinMask

/** GL-thread only, lazily instantiated for the opt-in experiment. Stage A has already drawn
 * without a packed mask. Reader and writer use that same latch, quad and RT input viewport.
 * The attachment survives the synchronous render call and is never attached to the color FBO. */
internal class NativeMaskPass(private val engine:MTRtEffectRender,private val w:Int,private val h:Int) {
    private val slot=NativeMaskSlot { id,x,y -> writeSkinSlot(engine,id,x,y);LiveAb.nativeWrite(id) }
    private val inverse=FloatArray(16)
    private val inputs=mutableMapOf<Boolean,Pair<Int,MtSkinMask>>()
    private var tex=0;private var fbo=0
    private val query=IntArray(1)
    private val channelMask=BooleanArray(4)
    private fun state(p:Int):Int {glGetIntegerv(p,query,0);return query[0]}
    private val wantsTexture=engine.getRtEffectDataRequire(MTRtEffectRender.EffectDataRequireType.EffectRequire_SkinSegmentTexture.ordinal)
    private val wantsData=engine.getRtEffectDataRequire(MTRtEffectRender.EffectDataRequireType.EffectRequire_SkinSegmentData.ordinal)

    fun frame(on:Boolean, twoD:Boolean, input:Int, bitmap:Bitmap?, uv:FloatArray,
              makeTexture:()->Int,makeFbo:(Int)->Int,link:(String)->Int,quad:()->Unit) {
        if(on) LiveAb.nativeRequire(wantsTexture,wantsData)
        slot.frame(on,w,h) {
            if(bitmap==null || !Matrix.invertM(inverse,0,uv,0) || !inverse.all {it.isFinite()}) return@frame 0
            // Post-BeautyBlit contract: attribs 0/1 disabled, blend off, unit 0 active,
            // input target unbound, RT-sized viewport, quad pointers installed. Restore all other bindings touched.
            val prevFbo=state(GL_FRAMEBUFFER_BINDING);val prevProgram=state(GL_CURRENT_PROGRAM)
            val prevActive=state(GL_ACTIVE_TEXTURE);glActiveTexture(GL_TEXTURE0);val prev0=state(GL_TEXTURE_BINDING_2D)
            glActiveTexture(GL_TEXTURE1);val prev1=state(GL_TEXTURE_BINDING_2D);glActiveTexture(GL_TEXTURE0)
            val target=if(twoD) GL_TEXTURE_2D else GL_TEXTURE_EXTERNAL_OES
            val scissor=glIsEnabled(GL_SCISSOR_TEST);val cull=glIsEnabled(GL_CULL_FACE)
            glGetBooleanv(GL_COLOR_WRITEMASK,channelMask,0)
            try {
                glDisable(GL_SCISSOR_TEST);glDisable(GL_CULL_FACE);glColorMask(true,true,true,true)
                if(tex==0) { tex=makeTexture(); fbo=makeFbo(tex) }
                glBindFramebuffer(GL_FRAMEBUFFER,fbo)
                check(fbo!=0 && tex!=0 && glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE)
                val (program,mask)=inputs.getOrPut(twoD){
                    val p=link(fragment(twoD));glUseProgram(p);glUniform1i(glGetUniformLocation(p,"uSrcTex"),0)
                    p to MtSkinMask()
                }
                glUseProgram(program); mask.apply(bitmap,uv,true)
                glActiveTexture(GL_TEXTURE0);glBindTexture(target,input);quad();glBindTexture(target,0)
                glFinish() // producer fence: RT may read from a shared EGL context
                check(glGetError()==GL_NO_ERROR){"independent skin-mask pass failed"}
                tex
            } finally {
                if(scissor) glEnable(GL_SCISSOR_TEST);if(cull) glEnable(GL_CULL_FACE)
                glColorMask(channelMask[0],channelMask[1],channelMask[2],channelMask[3])
                glActiveTexture(GL_TEXTURE0);glBindTexture(target,0)
                glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,prev1)
                glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,prev0);glActiveTexture(prevActive)
                glUseProgram(prevProgram);glBindFramebuffer(GL_FRAMEBUFFER,prevFbo)
            }
        }
    }
    fun release(){
        slot.frame(false,w,h){0}
        inputs.values.forEach{(program,mask)->mask.release();glDeleteProgram(program)};inputs.clear()
        if(fbo!=0) glDeleteFramebuffers(1,intArrayOf(fbo),0)
        if(tex!=0) glDeleteTextures(1,intArrayOf(tex),0)
    }
    companion object {
        fun fragment(twoD:Boolean)="""
            ${if(twoD) "" else "#extension GL_OES_EGL_image_external : require"}
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTexCoord;
            uniform ${if(twoD) "sampler2D" else "samplerExternalOES"} uSrcTex;
            uniform sampler2D uMask;
            uniform vec3 uMaskX,uMaskY;
            void main(){
                vec3 mp=vec3(vTexCoord,1.0);
                vec2 p=vec2(dot(uMaskX,mp),dot(uMaskY,mp));
                vec3 packedMask=texture2D(uMask,p).rgb;
                vec3 c=texture2D(uSrcTex,vTexCoord).rgb;
                float y=dot(c,vec3(0.299,0.587,0.114)); float warm=c.r-c.b;
                vec2 evidence=packedMask.gb;
                ${com.wltechblog.teleprompter.SkinMaskMotion.MATCH_WEIGHT}
                float inside=step(0.0,min(p.x,p.y))*step(max(p.x,p.y),1.0);
                float m=inside*packedMask.r*(1.0-rejectWeight);
                gl_FragColor=vec4(vec3(m),1.0);
            }
        """.trimIndent()
    }
}
