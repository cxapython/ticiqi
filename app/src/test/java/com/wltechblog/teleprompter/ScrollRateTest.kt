// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollRateTest {
    @Test fun speedDependsOnTimeNotFrameRate() {
        val sixtyFrames = ScrollRate(2f)
        val fiftyFrames = ScrollRate(2f)
        val differentlySpaced = (1..60).sumOf { sixtyFrames.pixelsForFrame(100, if (it <= 40) 17 else 16) }
        val evenlySpaced = (1..50).sumOf { fiftyFrames.pixelsForFrame(100, 20) }
        assertEquals(200, differentlySpaced)
        assertEquals(differentlySpaced, evenlySpaced)
    }

    @Test fun changingSliderSpeedAppliesOnNextFrameWithoutReset() {
        val rate = ScrollRate(1f)
        assertEquals(0, rate.pixelsForFrame(10, 50))
        assertEquals(5, rate.pixelsForFrame(100, 50))
        assertEquals(0, rate.pixelsForFrame(10, 50))
    }

    @Test fun minimumSpeedStillMovesWhenFractionsAccumulate() {
        val rate = ScrollRate(1f)
        val total = (1..600).sumOf { rate.pixelsForFrame(1, 16) }
        val subsequent = (1..50).sumOf { rate.pixelsForFrame(1, 16) }
        assertEquals(0, total)
        assertTrue(subsequent > 0)
    }

    @Test fun longGapIsCappedAndResetClearsRemainder() {
        val rate = ScrollRate(1f)
        assertEquals(6, rate.pixelsForFrame(100, 5_000))
        rate.reset()
        assertEquals(0, rate.pixelsForFrame(100, 6))
        assertEquals(1, rate.pixelsForFrame(100, 6))
        assertEquals(0, rate.pixelsForFrame(100, -10))
    }
}
