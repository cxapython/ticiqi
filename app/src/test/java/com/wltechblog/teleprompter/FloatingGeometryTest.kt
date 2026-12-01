package com.wltechblog.teleprompter

import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingGeometryTest {
    @Test fun scalesPreviewWithoutChangingItsAspectRatio() {
        assertEquals(110, previewHeight(88))
        assertEquals(88, previewWidthForHeight(110))
        assertEquals(128f, resizedPreviewWidth(88f, FloatPoint(-40f, -50f)), 0.01f)
        assertEquals(56f, resizedPreviewWidth(88f, FloatPoint(32f, 40f)), 0.01f)
    }

    @Test fun keepsFloatingPreviewInReadingArea() {
        val readingArea = DragRegion(16f, 80f, 260f, 420f)
        assertEquals(FloatPoint(100f, 200f), readingArea.clamp(FloatPoint(100f, 200f)))
        assertEquals(FloatPoint(100f, 420f), readingArea.clamp(FloatPoint(100f, 480f)))
        assertEquals(FloatPoint(260f, 80f), readingArea.clamp(FloatPoint(300f, -20f)))
    }

    @Test fun normalizedPositionSurvivesAreaChangesAndCollapsedRanges() {
        val portrait = DragRegion(0f, 0f, 100f, 300f)
        val landscape = DragRegion(0f, 0f, 400f, 100f)
        val anchor = portrait.toFraction(FloatPoint(25f, 150f))
        assertEquals(FloatPoint(100f, 50f), landscape.fromFraction(anchor))
        val collapsed = DragRegion(0f, 0f, 0f, 100f)
        assertEquals(FloatPoint(0f, 0.5f), collapsed.toFraction(FloatPoint(50f, 50f)))
        assertEquals(FloatPoint(0f, 50f), collapsed.fromFraction(anchor))
    }
}
