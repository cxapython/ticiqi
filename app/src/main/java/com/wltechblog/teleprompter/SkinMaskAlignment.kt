// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import kotlin.math.abs
import kotlin.math.min

/** Bounds and corresponding landmarks in the upright snapshot used by the segmenter. */
internal class SkinMaskFace(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    private val landmarks: FloatArray = FloatArray(0)
) {
    fun alignsWith(latest: SkinMaskFace): Boolean {
        val xSpan = min(right - left, latest.right - latest.left)
        val ySpan = min(bottom - top, latest.bottom - latest.top)
        if (!(xSpan > 0f && ySpan > 0f &&
                abs(left - latest.left) <= xSpan * 0.22f && abs(right - latest.right) <= xSpan * 0.22f &&
                abs(top - latest.top) <= ySpan * 0.22f && abs(bottom - latest.bottom) <= ySpan * 0.22f)) {
            return false
        }
        // Also catch turns within a nearly unchanged face rect. Don't depend on optional
        // SDK yaw estimation or reject a mask for one noisy landmark (e.g. a blink).
        val newer = latest.landmarks
        if (landmarks.size != newer.size) return false
        var compared = 0
        var moved = 0
        for (i in 0 until landmarks.size - 1 step 2) {
            val dx = abs(landmarks[i] - newer[i])
            val dy = abs(landmarks[i + 1] - newer[i + 1])
            if (!dx.isFinite() || !dy.isFinite()) continue
            compared++
            if (dx > xSpan * 0.12f || dy > ySpan * 0.12f) moved++
        }
        return moved < maxOf(3, (compared + 2) / 3)
    }
}

/** A face-only result must not renew the mask's capture time or move its reference pose. */
internal fun isSkinMaskAligned(maskFace: SkinMaskFace?, latestFace: SkinMaskFace?): Boolean = when {
    maskFace == null || latestFace == null -> maskFace === latestFace
    else -> maskFace.alignsWith(latestFace)
}
