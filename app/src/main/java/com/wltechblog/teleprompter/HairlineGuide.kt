// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import kotlin.math.abs

/** A face-relative measurement that can follow newer landmark frames without re-running the mask. */
internal data class HairlineGuide(val position: Float, val gain: Float) {
    fun apply(face: FaceGeometry): FaceGeometry = face.copy(
        forehead = face.forehead + face.down * (position * face.foreheadDepth), foreheadGain = gain
    )

    companion object {
        val ESTIMATE = HairlineGuide(0f, 0.55f)
        private val COVERED = HairlineGuide(0f, 0f)

        /** Look for a skin-to-hair transition across the center of the forehead, not at the temples. */
        fun fromMask(face: FaceGeometry, hairAt: (FacePoint) -> Boolean?): HairlineGuide {
            val top = face.forehead - face.down * (face.foreheadDepth * 0.18f)
            val edges = ArrayList<Float>(5)
            var covered = 0
            for (column in -2..2) {
                val center = top + face.across * (column * 0.078f * face.width)
                fun hair(step: Int) = hairAt(center + face.down * (step * 0.055f * face.foreheadDepth))
                // A fringe extending over the lower forehead would get stretched by the warp.
                if (hair(8) == true && (hair(9) == true || hair(10) == true)) {
                    covered++
                    continue
                }
                if (hair(8) != false) continue
                var previousHair = false
                for (step in 7 downTo -10) {
                    val isHair = hair(step) ?: break
                    if (isHair && previousHair) {
                        edges += (step + 1) * 0.055f
                        break
                    }
                    previousHair = isHair
                }
            }
            if (covered >= 2) return COVERED
            if (edges.size < 3) return if (covered > 0) COVERED else ESTIMATE
            edges.sort()
            val line = edges[edges.size / 2]
            // Side-swept bangs and fragmented masks should not drag the apparent hairline sideways.
            if (edges.count { abs(it - line) < 0.19f } < 3 || line > 0.25f) return COVERED
            return HairlineGuide((line - 0.12f).coerceIn(-0.50f, 0.14f), if (covered == 0) 1f else 0.45f)
        }
    }
}
