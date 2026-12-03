package com.wltechblog.teleprompter.mtlab

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.BeautyCameraRoute
import com.wltechblog.teleprompter.BeautySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the actual MT detector-to-renderer bridge using the bundled test portrait. */
class MtRtFaceBridgeAcceptanceTest {
    @Test fun mtRtFaceBridgeFromFixture() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val portrait = inst.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)!!
        MtRtPassthrough.reset()
        MtRealtimeEngine.resetCounters()
        try {
            withSyntheticBeautySurface(inst.targetContext, Size(portrait.width, portrait.height),
                BeautyCameraRoute.M3, BeautySettings(skin = 60, brighten = 50)) { post ->
                val deadline = SystemClock.uptimeMillis() + 10_000L
                while (SystemClock.uptimeMillis() < deadline && MtRtPassthrough.faceInjects < 3) {
                    post { it.drawBitmap(portrait, 0f, 0f, null) }
                    Thread.sleep(33L)
                }
            }
            val detects = MtRealtimeEngine.detects
            val found = MtRealtimeEngine.detectsWithFaces
            val injects = MtRtPassthrough.faceInjects
            val faces = MtRtPassthrough.lastFaceCount
            val errors = MtRtPassthrough.glErrors
            val degraded = MtRtPassthrough.degraded
            Log.i("MtRtFaceBridgeAccept", "fixture detects=$detects found=$found injects=$injects " +
                "faces=$faces errors=$errors degraded=$degraded")
            assertEquals("GL errors during bridge", 0, errors)
            assertFalse("bridge degraded", degraded)
            assertTrue("fixture face not stably detected: $found/$detects", found * 2 >= detects && found > 0)
            assertTrue("FaceData never injected", injects > 0)
            assertTrue("last injected face count $faces < 1", faces >= 1)
        } finally {
            portrait.recycle()
        }
    }
}
