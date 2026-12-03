package com.wltechblog.teleprompter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoBeautyLevelsTest {
    @Test fun isolatedSlidersAndSignedTemperature() {
        assertFalse(BeautySettings().enabled)
        assertTrue(BeautySettings(ruddy = 60).enabled)
        assertTrue(BeautySettings(temperature = -60).enabled)
        assertEquals(VideoBeauty.Levels(0f, 0f, 0.6f, 0f), VideoBeauty.levels(BeautySettings(ruddy = 60)))
        assertEquals(VideoBeauty.Levels(0f, 0f, 0f, -0.6f), VideoBeauty.levels(BeautySettings(temperature = -60)))
        assertEquals(VideoBeauty.Levels(0.6f, 0.5f, 0.4f, 0.3f),
            VideoBeauty.levels(BeautySettings(skin = 60, brighten = 50, ruddy = 40, temperature = 30)))
    }

    @Test fun outOfRangeValuesAreClampedAtTheRendererBoundary() {
        assertEquals(VideoBeauty.Levels(1f, 0f, 1f, -1f),
            VideoBeauty.levels(BeautySettings(skin = 101, brighten = -10, ruddy = 180, temperature = -120)))
    }
}
