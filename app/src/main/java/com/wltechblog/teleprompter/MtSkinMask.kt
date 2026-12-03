// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix

/**
 * Owns the GL texture carrying the MT skin mask and the uniforms of the shared
 * CameraX program that gate smoothing to it (FaceWarp-style: uniforms persist on
 * the program, so they are set once per mask update before renderer.render()).
 *
 * The mask bitmap comes from the same snapshot/uv pair FaceTracker consumes, so the
 * shader samples it through the inverse of that uv affine: maskUv = A^-1 * cameraUv.
 */
internal class MtSkinMask(cameraSamplerName: String? = null) {
    // CameraX 1.3.4 uses unit 0 for OES and overwrites unit 1 with snapshot()'s FBO texture.
    // M3 Stage A also uses this binding in its own blit program.
    private companion object { const val MASK_UNIT = 2 }

    private val program = IntArray(1).also {
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, it, 0)
    }[0]
    private val sampler = location("uMask")
    private val cameraSampler = cameraSamplerName?.let { location(it) } ?: -1
    private val guard = location("uMaskMotionGuard")
    private val maskX = location("uMaskX")
    private val maskY = location("uMaskY")
    private val enabled = location("uMaskEnabled")
    private var textureId = 0
    private var uploaded: Bitmap? = null
    private val inverse = FloatArray(16)

    private fun location(name: String) = GLES20.glGetUniformLocation(program, name)

    init {
        // Keep the 2D sampler distinct from the OES source even when the mask is disabled.
        // A valid binding is necessary, but does not by itself diagnose a black window.
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + MASK_UNIT)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, java.nio.ByteBuffer.allocateDirect(4))
        if (sampler >= 0) GLES20.glUniform1i(sampler, MASK_UNIT)
        GLES20.glUniform1f(enabled, 0f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    /** NORMAL only: reassert the inputs of this program after the external frame is latched. */
    fun bindNormalFrame(cameraTexture: Int) {
        check(cameraSampler >= 0 && sampler >= 0)
        GLES20.glUseProgram(program)
        GLES20.glUniform1i(cameraSampler, 0)
        GLES20.glUniform1i(sampler, MASK_UNIT)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + MASK_UNIT)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
    }

    /**
     * Upload [mask] when it changed and gate smoothing to it. With [enable] false the
     * shader keeps its original color-based skin estimate (the MT-off fallback path).
     */
    fun apply(mask: Bitmap?, uv: FloatArray, enable: Boolean, matchSource: Boolean = false): Boolean {
        if (PreviewPair.ENABLED) LiveAb.mask(false)
        if (!enable || mask == null || sampler < 0) {
            uploaded = null
            GLES20.glUniform1f(enabled, 0f)
            return false
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + MASK_UNIT)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        val changed = uploaded !== mask
        if (changed) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, mask, 0)
            uploaded = mask
        }
        if (Matrix.invertM(inverse, 0, uv, 0)) {
            GLES20.glUniform3f(maskX, inverse[0], inverse[4], inverse[12])
            GLES20.glUniform3f(maskY, inverse[1], inverse[5], inverse[13])
            GLES20.glUniform1f(enabled, 1f)
            GLES20.glUniform1f(guard, if (matchSource) 1f else 0f)
            if (PreviewPair.ENABLED) LiveAb.guarded(matchSource)
            if (PreviewPair.ENABLED) LiveAb.sampled(mask,textureId,changed,inverse)
        } else {
            GLES20.glUniform1f(enabled, 0f)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        return changed
    }

    fun release() {
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        uploaded = null
    }
}
