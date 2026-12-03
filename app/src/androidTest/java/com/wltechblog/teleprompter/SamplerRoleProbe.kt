// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.opengl.GLES20.*
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Test-only: keep one latched SurfaceTexture, sentinel texture and EGL context throughout. */
internal object SamplerRoleProbe {
    const val sentinel = 57
    fun fragment(s: String, uv: String, variant: String): String {
        val oes = "uniform samplerExternalOES $s;"
        val two = "uniform sampler2D uMask;"
        val c = "vec4 c = texture2D($s, $uv);"
        val m = "vec4 m = texture2D(uMask, $uv);"
        return """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 $uv;
            ${when (variant) { "oes" -> oes; "2d" -> two; "decl" -> "$two $oes"; else -> "$oes $two" }}
            uniform int role;
            void main() {
                ${when (variant) {
                    "oes" -> "$c gl_FragColor = c;"
                    "2d" -> "$m gl_FragColor = m;"
                    else -> (if (variant == "use") "$m $c" else "$c $m") +
                        " gl_FragColor = role == 0 ? c : m;"
                }}
            }
        """.trimIndent()
    }

    fun texture(): Int {
        val id = IntArray(1); glGenTextures(1, id, 0)
        glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, id[0])
        for (key in listOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, key, GL_NEAREST)
        for (key in listOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, key, GL_CLAMP_TO_EDGE)
        val texel = ByteBuffer.allocateDirect(4).apply { put(byteArrayOf(sentinel.toByte(), 12, 31, -1)); rewind() }
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, texel)
        glActiveTexture(GL_TEXTURE0); return id[0]
    }

    private fun shader(type: Int, src: String): Int = glCreateShader(type).also { id ->
        glShaderSource(id, src); glCompileShader(id)
        val ok = IntArray(1); glGetShaderiv(id, GL_COMPILE_STATUS, ok, 0); check(ok[0] != 0) { glGetShaderInfoLog(id) }
    }

    fun direct(camera: Int, mask: Int, report: (String, Int, List<Int>, Int) -> Unit) {
        val fb = IntArray(1)
        glGenFramebuffers(1, fb, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, fb[0])
        // Sample the center and background into a private 2x1 RGBA texture (no RGBA4 quantization).
        val out = IntArray(1); glGenTextures(1, out, 0); glActiveTexture(GL_TEXTURE3); glBindTexture(GL_TEXTURE_2D, out[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 2, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, out[0], 0)
        glBindTexture(GL_TEXTURE_2D, 0); check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        glViewport(0, 0, 2, 1); glBindBuffer(GL_ARRAY_BUFFER, 0)
        val vertices = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f,-1f, 1f,-1f, -1f,1f, 1f,1f)); rewind()
        }
        val vs = shader(GL_VERTEX_SHADER, "attribute vec2 pos; varying vec2 uv; void main(){gl_Position=vec4(pos,0.,1.);uv=vec2(0.28-0.44*pos.x,0.5);}")
        try { for (variant in listOf("oes", "2d", "base", "decl", "use")) {
            val fs = shader(GL_FRAGMENT_SHADER, fragment("sTexture", "uv", variant)); val p = glCreateProgram()
            glAttachShader(p, vs); glAttachShader(p, fs); glLinkProgram(p); glDeleteShader(fs)
            val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0); check(ok[0] != 0) { glGetProgramInfoLog(p) }
            glUseProgram(p); val pos = glGetAttribLocation(p, "pos"); glEnableVertexAttribArray(pos)
            glVertexAttribPointer(pos, 2, GL_FLOAT, false, 0, vertices)
            val s = glGetUniformLocation(p, "sTexture"); val m = glGetUniformLocation(p, "uMask")
            check((s >= 0) == (variant != "2d") && (m >= 0) == (variant != "oes"))
            try { for (cameraUnit in listOf(0, 2)) for (cameraLast in listOf(false, true)) {
                val maskUnit = 2-cameraUnit
                // Reset both targets first so a previous trial cannot satisfy the next bind.
                for (unit in listOf(0,2)) { glActiveTexture(GL_TEXTURE0+unit); glBindTexture(GL_TEXTURE_EXTERNAL_OES,0); glBindTexture(GL_TEXTURE_2D,0) }
                glUseProgram(p); glUniform1i(s, cameraUnit); glUniform1i(m, maskUnit)
                for (isCamera in listOf(!cameraLast, cameraLast)) {
                    glActiveTexture(GL_TEXTURE0 + if (isCamera) cameraUnit else maskUnit)
                    glBindTexture(if (isCamera) GL_TEXTURE_EXTERNAL_OES else GL_TEXTURE_2D, if (isCamera) camera else mask)
                }
                glActiveTexture(GL_TEXTURE0)
                for (role in (if (s < 0) 1 else 0)..(if (m < 0) 0 else 1)) {
                    glUniform1i(glGetUniformLocation(p, "role"), role); glClearColor(1f,0f,1f,1f); glClear(GL_COLOR_BUFFER_BIT)
                    glDrawArrays(GL_TRIANGLE_STRIP,0,4); val pix = ByteBuffer.allocateDirect(8)
                    glReadPixels(0,0,2,1,GL_RGBA,GL_UNSIGNED_BYTE,pix)
                    val err = glGetError()
                    report("direct/$variant oes=$cameraUnit mask=$maskUnit cameraLast=$cameraLast loc=$s,$m", role, listOf(0,4).map { pix[it].toInt() and 255 }, err)
                }
            } } finally { glDisableVertexAttribArray(pos); glDeleteProgram(p) }
        } } finally {
            glUseProgram(0); glDeleteShader(vs); glBindFramebuffer(GL_FRAMEBUFFER,0); glDeleteFramebuffers(1,fb,0)
            glDeleteTextures(1,out,0)
        }
    }
}
