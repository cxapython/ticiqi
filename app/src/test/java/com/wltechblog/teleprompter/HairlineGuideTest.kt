// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HairlineGuideTest {
    private val horizontal = FaceGeometry(
        FacePoint(1f, 0f), FacePoint(0f, 1f), FacePoint(0.25f, 0.55f), FacePoint(0.75f, 0.55f),
        FacePoint(0.39f, 0.41f), FacePoint(0.61f, 0.41f), FacePoint(0.10f, 0.10f),
        FacePoint(0.50f, 0.28f), 0.52f, 0.61f, 0.20f,
        FacePoint(0.30f, 0.69f), FacePoint(0.70f, 0.69f), FacePoint(0.05f, 0.05f), FacePoint(1f, 1f)
    )

    @Test fun followsAnExposedHairlineAlongTheRotatedFaceAxis() {
        fun rotate(p: FacePoint) = FacePoint(1f - p.y, p.x)
        val rotated = horizontal.copy(across = FacePoint(0f, 1f), down = FacePoint(-1f, 0f), forehead = rotate(horizontal.forehead))
        val guide = HairlineGuide.fromMask(horizontal) { it.y < 0.224f }
        val rotatedGuide = HairlineGuide.fromMask(rotated) { it.x > 1f - 0.224f }
        assertEquals(1f, guide.gain, 0f)
        assertEquals(guide, rotatedGuide)
        assertTrue(guide.apply(horizontal).forehead.y < horizontal.forehead.y - 0.02f)
    }

    @Test fun fringeOverCenterForeheadDisablesOnlyForeheadWarp() {
        val guide = HairlineGuide.fromMask(horizontal) { it.y < 0.36f && it.x < 0.55f }
        val result = guide.apply(horizontal)
        assertEquals(0f, result.foreheadGain, 0f)
        assertEquals(horizontal.eye0, result.eye0)
        assertEquals(horizontal.jaw0, result.jaw0)
    }

    @Test fun noUsableMaskUsesAConservativeEstimate() {
        assertEquals(HairlineGuide.ESTIMATE, HairlineGuide.fromMask(horizontal) { false })
        assertEquals(HairlineGuide.ESTIMATE, HairlineGuide.fromMask(horizontal) { null })
    }
}
