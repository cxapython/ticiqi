package com.wltechblog.teleprompter.mtlab

import android.opengl.GLES20.*
import com.wltechblog.teleprompter.BeautySettings
import com.wltechblog.teleprompter.VideoBeauty
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Independent pbuffer draw: no native engine, LUT, masks or face packets. */
internal class MotionSkinOnly(val w: Int, val h: Int, val legacy: Boolean) {
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f)); position(0)
    }
    private val program = glCreateProgram()
    init {
        fun attach(type: Int, source: String) {
            val shader = glCreateShader(type); glShaderSource(shader,source); glCompileShader(shader)
            val ok = IntArray(1); glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0)
            check(ok[0] != 0) { glGetShaderInfoLog(shader) }; glAttachShader(program,shader); glDeleteShader(shader)
        }
        attach(GL_VERTEX_SHADER,"attribute vec2 p; varying vec2 vTexCoord; void main(){vTexCoord=(p+1.0)*0.5;gl_Position=vec4(p,0.0,1.0);}")
        val fragment = if (legacy) LegacyMotionSkin.fragmentShader(0,"sourceTex","vTexCoord",w,h,true,true)
            .replace("#extension GL_OES_EGL_image_external : require", "").replace("samplerExternalOES", "sampler2D")
        else VideoBeauty.fragmentShader(0,"sourceTex","vTexCoord",w,h,reshape=true,adjustableSkin=true,texture2DInput=true)
        attach(GL_FRAGMENT_SHADER,fragment); glBindAttribLocation(program,0,"p"); glLinkProgram(program)
        val ok=IntArray(1);glGetProgramiv(program,GL_LINK_STATUS,ok,0);check(ok[0]!=0){glGetProgramInfoLog(program)}
    }
    fun draw(tex:Int, settings:BeautySettings) {
        glBindFramebuffer(GL_FRAMEBUFFER,0); glViewport(0,0,w,h); glDisable(GL_BLEND); glUseProgram(program)
        val loc=glGetUniformLocation(program,"uSkinLevels");check(loc>=0)
        if(legacy) glUniform2f(loc,settings.skin/100f,settings.brighten/100f) else VideoBeauty.levels(settings).upload(loc)
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,tex);glVertexAttribPointer(0,2,GL_FLOAT,false,0,quad)
        glEnableVertexAttribArray(0);glDrawArrays(GL_TRIANGLE_STRIP,0,4);glDisableVertexAttribArray(0)
    }
    fun close() = glDeleteProgram(program)
}
