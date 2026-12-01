// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.opengl.Matrix

/** Matches the producer transform CameraX removes in SurfaceOutputImpl (CameraX 1.3.4). */
internal fun cameraTextureOrientation(sensorOrientation: Int, mirrored: Boolean): FloatArray = FloatArray(16).apply {
    Matrix.setIdentityM(this, 0)
    Matrix.translateM(this, 0, 0f, 1f, 0f)
    Matrix.scaleM(this, 0, 1f, -1f, 1f)
    Matrix.translateM(this, 0, 0.5f, 0.5f, 0f)
    Matrix.rotateM(this, 0, sensorOrientation.toFloat(), 0f, 0f, 1f)
    Matrix.translateM(this, 0, -0.5f, -0.5f, 0f)
    if (mirrored) {
        Matrix.translateM(this, 0, 1f, 0f, 0f)
        Matrix.scaleM(this, 0, -1f, 1f, 1f)
    }
}

/** Convert an upright bitmap (top-left origin) to UVs of the OES texture sampled by the warp. */
internal class CameraTextureTransform(sensorOrientation: Int? = null, mirrored: Boolean = false) {
    private val undoCameraOrientation = sensorOrientation?.let { degrees ->
        val cameraOrientation = cameraTextureOrientation(degrees, mirrored)
        val inverse = FloatArray(16)
        check(Matrix.invertM(inverse, 0, cameraOrientation, 0))
        // Preserve the normal GL vertical flip, but remove the sensor orientation and mirror.
        FloatArray(16).apply { Matrix.multiplyMM(this, 0, inverse, 0, bitmapToBufferMatrix(0), 0) }
    }
    private val fromBuffer = FloatArray(16)
    private val intoBuffer = FloatArray(16)

    fun update(source: FloatArray) {
        val correction = undoCameraOrientation
        if (correction == null) source.copyInto(fromBuffer)
        else Matrix.multiplyMM(fromBuffer, 0, source, 0, correction, 0)
    }

    fun upright(rotation: Int): FloatArray = FloatArray(16).also {
        Matrix.multiplyMM(it, 0, fromBuffer, 0, bitmapToBufferMatrix(rotation), 0)
    }

    /** Maps UVs in place back to raw camera buffer coordinates (top-left origin). */
    fun mapToBuffer(points: FloatArray, width: Int, height: Int): Boolean {
        if (!Matrix.invertM(intoBuffer, 0, fromBuffer, 0)) return false
        for (index in points.indices step 2) {
            val u = points[index]
            val v = points[index + 1]
            points[index] = (intoBuffer[0] * u + intoBuffer[4] * v + intoBuffer[12]) * width
            points[index + 1] = (1f - (intoBuffer[1] * u + intoBuffer[5] * v + intoBuffer[13])) * height
        }
        return true
    }
}
