package com.wltechblog.teleprompter.mtlab

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.impl.CameraInternal
import androidx.core.util.Consumer
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.BeautySettings
import com.wltechblog.teleprompter.VideoBeautyProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** No-face self-check of the real OES/processor/LUT/output chain. Only a generated
 * color card enters the SurfaceRequest; neither camera nor microphone is opened. */
@SuppressLint("RestrictedApi")
class MtRtChainSelfCheckTest {
    companion object {
        const val TAG = "MtRtChainSelfCheck"
        const val WARMUP_MS = 8_000L
        const val WINDOW_MS = 5_000L
    }

    @Test fun mtRtChainNoFaceSelfCheck() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val settings = BeautySettings(skin = 60, brighten = 50, ruddy = 40, temperature = 30)
        MtRtPassthrough.reset()
        MtRealtimeEngine.resetCounters()
        val size = Size(1280, 720)
        val errors = AtomicReference<Throwable?>()
        val ready = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val drain = HandlerThread("MtRtSelfCheck-drain").apply { start() }
        val reader = ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(drain.looper))
        val processor = VideoBeautyProcessor(app, settings, { ready.countDown() },
            { _, error -> errors.set(error) }, { _, error -> errors.set(error) },
            onMtError = { _, error -> errors.set(error) }, mtEnabled = true, mtRtPassthrough = true)
        val output = object : SurfaceOutput {
            override fun getSurface(executor: Executor, listener: Consumer<SurfaceOutput.Event>) = reader.surface
            override fun getTargets() = CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE
            override fun getSize() = size
            override fun close() = closed.countDown()
            override fun updateTransformMatrix(updated: FloatArray, original: FloatArray) {
                original.copyInto(updated)
            }
        }
        val fakeCamera = Proxy.newProxyInstance(CameraInternal::class.java.classLoader,
            arrayOf(CameraInternal::class.java)) { _, method, _ ->
            error("unexpected test camera call: ${method.name}")
        } as CameraInternal
        val request = SurfaceRequest(size, fakeCamera) {}
        request.updateTransformationInfo(SurfaceRequest.TransformationInfo.of(
            Rect(0, 0, size.width, size.height), 0, Surface.ROTATION_0, false, Matrix(), false))
        try {
            processor.onOutputSurface(output)
            processor.onInputSurface(request)
            val input = request.deferrableSurface.surface.get(5, TimeUnit.SECONDS)
            val paint = Paint().apply { color = Color.rgb(200, 160, 140) }
            fun feed(durationMs: Long) {
                val start = SystemClock.elapsedRealtimeNanos()
                val end = start + durationMs * 1_000_000L
                var next = start
                while (SystemClock.elapsedRealtimeNanos() < end) {
                    errors.get()?.let { throw AssertionError("realtime surface chain failed", it) }
                    val canvas = input.lockHardwareCanvas()
                    try {
                        canvas.drawColor(Color.rgb(128, 128, 128))
                        canvas.drawRect(0f, 0f, size.width / 2f, size.height.toFloat(), paint)
                    } finally {
                        input.unlockCanvasAndPost(canvas)
                    }
                    next += 1_000_000_000L / 30
                    val waitMs = (next - SystemClock.elapsedRealtimeNanos()) / 1_000_000L
                    if (waitMs > 0) Thread.sleep(waitMs)
                }
            }
            feed(WARMUP_MS)
            assertTrue("no frames reached the output surface", ready.count == 0L)
            assertTrue("mtrteffectcore chain not initialized (stage=${MtRtPassthrough.initStage} " +
                "error=${MtRtPassthrough.lastError} frames=${MtRtPassthrough.framesRendered} " +
                "glErrors=${MtRtPassthrough.glErrors} degraded=${MtRtPassthrough.degraded})",
                MtRtPassthrough.engineReady)
            assertTrue("LUT kernel config not loaded", MtRtPassthrough.kernelConfigLoaded)
            assertTrue("beauty sliders never applied",
                MtRtPassthrough.beautyApplies > 0)

            val framesBefore = MtRtPassthrough.framesRendered
            val kernelBefore = MtRtPassthrough.kernelRenders
            val wallBefore = System.currentTimeMillis()
            feed(WINDOW_MS)
            val wallS = (System.currentTimeMillis() - wallBefore) / 1000.0
            val renderFps = (MtRtPassthrough.framesRendered - framesBefore) / wallS
            val kernelFps = (MtRtPassthrough.kernelRenders - kernelBefore) / wallS

            val frames = MtRtPassthrough.framesRendered
            val glErrors = MtRtPassthrough.glErrors
            val degraded = MtRtPassthrough.degraded
            val kernelErrors = MtRtPassthrough.kernelErrors
            val maskInjects = MtRtPassthrough.maskInjects
            val line = String.format(
                Locale.US,
                "RT selfcheck synthetic 1280x720/30 frames=%d renderFps=%.1f kernelFps=%.1f kernelRenders=%d " +
                    "beautyApplies=%d beautyConfigRet=%b maskUploads=%d require3DFace=%b " +
                    "requireSkinMask=%b glErrors=%d kernelErrors=%d degraded=%b",
                frames, renderFps, kernelFps, MtRtPassthrough.kernelRenders,
                MtRtPassthrough.beautyApplies, MtRtPassthrough.beautyConfigLoaded,
                maskInjects, MtRtPassthrough.require3DFace, MtRtPassthrough.requireSkinMask,
                glErrors, kernelErrors, degraded,
            )
            Log.i(TAG, line)
            inst.sendStatus(0, android.os.Bundle().apply { putString("selfCheck", line) })
            assertEquals("GL errors during chain: $glErrors", 0, glErrors)
            assertFalse("passthrough degraded", degraded)
            assertEquals("kernel stage errors: $kernelErrors", 0, kernelErrors)
            assertTrue("too few frames rendered: $frames", frames > 150)
            assertTrue("render fps too low: $renderFps", renderFps >= 25.0)
            assertTrue("kernel LUT stage not rendering", MtRtPassthrough.kernelRenders > 0)
            assertTrue("skin mask never reached the rendering pass", maskInjects > 0)
            assertEquals("the generated card must not contain a face", 0, MtRtPassthrough.lastFaceCount)
            assertFalse("RT chain unexpectedly requires 3DFaceData",
                MtRtPassthrough.require3DFace)
            val dir = File(app.getExternalFilesDir(null), "mtlab-realtime-beauty")
            dir.mkdirs()
            File(dir, "chain-selfcheck.txt").writeText(line + "\n")
            Log.i(TAG, "report.saved ${dir.absolutePath}/chain-selfcheck.txt")
        } finally {
            request.deferrableSurface.close()
            processor.close()
            val didClose = closed.await(5, TimeUnit.SECONDS)
            reader.setOnImageAvailableListener(null, null)
            drain.quitSafely()
            drain.join(2_000)
            reader.close()
            assertTrue("output surface not released", didClose)
        }
    }
}
