// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import org.junit.Assert.*
import org.junit.Test

class ClassicPresetTest {
    @Test fun measuredControlsAndNeutralUnmappedChannels() {
        assertEquals(BeautySettings(skin = 64, brighten = 50, slim = 50, eyes = 50,
            classicWhitening = true), BeautySettings.Classic)
        assertFalse(BeautySettings.Natural.classicWhitening)
        assertFalse(BeautySettings(classicWhitening = true).enabled)
    }

    @Test fun classicCurveIsLocalMonotoneAndHasTheSameEndpoints() {
        val preset = BeautySettings.Classic
        fun levels(n: Int) = VideoBeauty.levels(preset.copy(brighten = n))
        assertEquals(0f, levels(-1).whiten, 0f)
        assertEquals(1f, levels(101).whiten, 0f)
        assertEquals(0.875f, levels(50).whiten, 0.00001f)
        assertTrue((0 until 100).all { levels(it).whiten < levels(it + 1).whiten })
        assertEquals(levels(50).copy(whiten = 0.5f), VideoBeauty.levels(preset.copy(classicWhitening = false)))
    }
}
