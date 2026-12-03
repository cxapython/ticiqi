package com.wltechblog.teleprompter.mtlab

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class MtFaceStillTest {
    @Test fun detectsLandmarksFromPortrait() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val face = inst.context.assets.open("reshape_portrait.jpg").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        try {
            val counts = MtFaceStill.detect(inst.targetContext, face)
            assertTrue("No landmarks returned: $counts", counts.any { it > 0 })
        } catch (e: Throwable) {
            Log.e(MtFaceStill.TAG, "probe.failed", e)
            throw e
        } finally { face.recycle() }
    }
}
