// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.opengl.GLES20

/** Two conservative sampling regions in the tracker's aspect-corrected camera coordinates. */
internal data class CheekRegion(val left: FacePoint, val right: FacePoint, val radius: Float) {
    companion object {
        fun from(face: FaceGeometry?): CheekRegion? = face?.run {
            val middle = cheek0.mix(cheek1, 0.5f)
            val r = minOf(width * 0.24f, height * 0.19f)
            if (!r.isFinite() || r <= 0f) null else
                CheekRegion(cheek0.mix(middle, 0.55f), cheek1.mix(middle, 0.55f), r)
        }
    }
}

internal class ToneUniforms(program: Int) {
    private val radius = GLES20.glGetUniformLocation(program, "uToneRadius")
    private val cheeks = GLES20.glGetUniformLocation(program, "uToneCheeks")

    fun apply(classic: Boolean, region: CheekRegion?) {
        if (radius < 0) return
        // Zero is also the GLES initial value: old/non-classic clients keep their exact path.
        GLES20.glUniform1f(radius, if (classic) region?.radius ?: -1f else 0f)
        if (classic && region != null) GLES20.glUniform4f(cheeks, region.left.x, region.left.y,
            region.right.x, region.right.y)
    }
}
