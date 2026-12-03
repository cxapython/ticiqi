// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinMaskAlignmentTest {
    private fun pose(left: Float = .30f, top: Float = .25f, right: Float = .60f, bottom: Float = .75f,
                     landmarks: FloatArray = FloatArray(0)) = SkinMaskFace(left, top, right, bottom, landmarks)

    @Test fun holdsMaskForSmallJitterWithoutResettingItsReference() {
        val capture = pose()
        val firstFaceOnly = pose(left = .335f, right = .635f)
        val secondFaceOnly = pose(left = .37f, right = .67f)
        assertTrue(isSkinMaskAligned(capture, firstFaceOnly))
        assertTrue(isSkinMaskAligned(firstFaceOnly, secondFaceOnly))
        assertFalse(isSkinMaskAligned(capture, secondFaceOnly))
    }

    @Test fun dropsMaskOnTurnEvenWhenItsBoundingBoxDoesNotMove() {
        val points = FloatArray(12) { if (it % 2 == 0) .39f else .50f }
        val capture = pose(landmarks = points)
        val blink = points.copyOf().also { it[1] -= .08f }
        assertTrue(isSkinMaskAligned(capture, pose(landmarks = blink)))
        val turned = points.copyOf().also { for (i in 0..4 step 2) it[i] += .05f }
        val latest = pose(landmarks = turned)
        assertFalse(isSkinMaskAligned(capture, latest))
        assertTrue(isSkinMaskAligned(latest, latest)) // a new segmentation restores it
    }

    @Test fun dropsMaskOnLargeVerticalShiftOrForeshortening() {
        assertFalse(isSkinMaskAligned(pose(), pose(top = .38f, bottom = .88f)))
        assertFalse(isSkinMaskAligned(pose(), pose(left = .39f, right = .51f)))
    }

    @Test fun handlesFaceAppearanceDisappearanceAndUnusableBounds() {
        assertFalse(isSkinMaskAligned(pose(), null))
        assertFalse(isSkinMaskAligned(null, pose()))
        assertTrue(isSkinMaskAligned(null, null)) // no facial anchor in either frame
        assertFalse(isSkinMaskAligned(pose(), pose(right = .30f)))
        assertFalse(isSkinMaskAligned(pose(), pose(left = Float.NaN)))
    }
}
