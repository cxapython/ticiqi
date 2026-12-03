// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.graphics.Bitmap

/** Keep evidence from the segmentation input with its mask, not with a later detection. */
internal object SkinMaskMotion {
    fun pack(image: Bitmap, data: ByteArray, w: Int, h: Int, stride: Int): Bitmap {
        val iw = image.width
        val ih = image.height
        val src = IntArray(iw * ih)
        image.getPixels(src, 0, iw, 0, 0, iw, ih)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = ((2 * y + 1) * ih / (2 * h)) * iw
            for (x in 0 until w) {
                val c = src[row + (2 * x + 1) * iw / (2 * w)]
                val r = c ushr 16 and 255
                val g = c ushr 8 and 255
                val b = c and 255
                val luma = (77 * r + 150 * g + 29 * b + 128) ushr 8
                val warmth = (r - b + 256) / 2
                val mask = data[y * stride + x].toInt() and 255
                out[y * w + x] = (255 shl 24) or (mask shl 16) or (luma shl 8) or warmth
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    const val MATCH_WEIGHT = """
        float mismatch = max(abs(y-evidence.x), abs(warm-(2.0*evidence.y-1.0)));
        float rejectWeight = smoothstep(0.025, 0.07, mismatch);
    """
}
