package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.ClassicFaceChart
import com.wltechblog.teleprompter.BeautySettings
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/** Production slider/shader/LUT probes with a fixture portrait and generated color card. */
class MtRtChannelQuantifyTest {
    companion object {
        const val TAG = "MtRtChannelQuantify"
        const val W = 224
        const val H = 224
    }

    private data class Metrics(
        val lum: Double, val variance: Double, val rb: Double, val clipped: Double,
    )

    @Test fun classicAfterRealtimeLutOnSyntheticFace() {
        MtRtPassthrough.reset()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val chart = ClassicFaceChart
        val face = Bitmap.createBitmap(chart.pixels(), W, H, Bitmap.Config.ARGB_8888)
        val thread = HandlerThread("GL-classic").apply { start() }
        val pass = MtRtPassthrough()
        var egl: Triple<EGLDisplay, EGLContext, EGLSurface>? = null
        try {
            runOnGl(thread) { egl = createEgl(W, H); pass.init(app, W, H) }
            val samples = chart.profiles.map { settings ->
                val count = MtRtPassthrough.kernelRenders
                val rgba = renderPixels(thread, pass, face, settings, chart.cheeks)
                check(MtRtPassthrough.kernelRenders > count) { "Final pixels must include the existing LUT" }
                chart.sample { x, y ->
                    val i = (y * W + x) * 4
                    Color.rgb(rgba.channel(i), rgba.channel(i + 1), rgba.channel(i + 2))
                }
            }
            val dir = File(app.cacheDir, "mtlab-classic-preset").apply { mkdirs() }
            File(dir, "after-lut.txt").writeText(samples.joinToString("\n"))
            chart.verify(samples)
        } finally {
            runOnGl(thread) {
                pass.release()
                egl?.let { (d, c, s) ->
                    EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(d, s); EGL14.eglDestroyContext(d, c); EGL14.eglTerminate(d)
                }
            }
            thread.quitSafely(); face.recycle()
        }
    }

    @Test fun channelQuantification() {
        MtRtPassthrough.reset()
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val portrait = inst.context.assets.open("reshape_portrait.jpg")
            .use { requireNotNull(BitmapFactory.decodeStream(it)) }
        assertTrue("portrait must be ${W}x$H", portrait.width == W && portrait.height == H)
        val identity = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
        val detectError = AtomicReference<Throwable?>(null)
        val engine = MtRealtimeEngine(app) { detectError.set(it) }
        val detected = try {
            engine.submit(portrait.copy(Bitmap.Config.ARGB_8888, false), identity,
                android.os.SystemClock.uptimeMillis(), 1)
            val deadline = android.os.SystemClock.uptimeMillis() + 15_000L
            var result: MtRealtimeEngine.Result? = null
            while (android.os.SystemClock.uptimeMillis() < deadline && detectError.get() == null) {
                result = engine.claimLatest()
                if (result != null) break
                Thread.sleep(50)
            }
            assertTrue("portrait detection failed: ${detectError.get()}", detectError.get() == null)
            requireNotNull(result) { "fixture detector timed out" }
        } finally {
            engine.close()
        }
        val face = detected.faces.firstOrNull() ?: error("fixture face not detected")
        val portraitMask = requireNotNull(detected.mask) { "fixture skin mask missing" }
        val packet = MtRtPassthrough.FacePacket(1, W, H, arrayOf(face.bounds),
            arrayOf(face.points), floatArrayOf(face.yaw), floatArrayOf(face.pitch),
            floatArrayOf(face.roll), intArrayOf(face.id))

        val card = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val halfMask = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(0x5eedL)
        for (y in 0 until H) for (x in 0 until W) {
            val n = random.nextInt(17) - 8
            card.setPixel(x, y, when {
                y < 112 -> Color.rgb(200 + n, 160 + n, 140 + n)
                y < 166 -> Color.rgb(128, 128, 128)
                else -> Color.rgb(248, 248, 248)
            })
            halfMask.setPixel(x, y, if (x < W / 2 && y < 112) Color.WHITE else Color.BLACK)
        }
        val flipX = identity.copyOf().apply { this[0] = -1f; this[12] = 1f }
        val glThread = HandlerThread("GLThread-quantify").apply { start() }
        val eglRef = AtomicReference<Triple<EGLDisplay, EGLContext, EGLSurface>?>(null)
        val pass = MtRtPassthrough()
        val report = StringBuilder()
        try {
            runOnGl(glThread) {
                eglRef.set(createEgl(W, H))
                pass.init(app, W, H)
                pass.updateFaces(packet)
                pass.updateSkinMask(portraitMask, detected.maskUv)
            }
            assertTrue("chain not ready: ${MtRtPassthrough.initStage} ${MtRtPassthrough.lastError}",
                MtRtPassthrough.engineReady)
            assertTrue("LUT kernel config not loaded", MtRtPassthrough.kernelConfigLoaded)
            assertTrue("compact beauty config not loaded", MtRtPassthrough.beautyConfigLoaded)

            if (InstrumentationRegistry.getArguments().getString("nativeConsumer") == "true") {
                runOnGl(glThread) { verifyNativeConsumer(pass, portrait) }
                return
            }
            val fr = face.bounds
            val faceBox = RectF(fr.left * W, fr.top * H, fr.right * W, fr.bottom * H)
            val cheek = RectF(83f, 105f, 109f, 128f) // same box as the baseline run
            val leftEye = RectF(73f, 88f, 98f, 102f)
            val rightEye = RectF(122f, 88f, 147f, 102f)
            val teeth = RectF(91f, 131f, 119f, 144f)
            val background = RectF(192f, 30f, 218f, 95f)
            val leftSkin = RectF(20f, 20f, 88f, 90f)
            val rightSkin = RectF(136f, 20f, 204f, 90f)
            val neutral = RectF(20f, 125f, 204f, 153f)
            val highlight = RectF(20f, 180f, 204f, 205f)
            fun render(bitmap: Bitmap, settings: BeautySettings) = renderPixels(glThread, pass, bitmap, settings)
            val base = render(portrait, BeautySettings())
            val whiten = render(portrait, BeautySettings(brighten = 60))
            val smooth = render(portrait, BeautySettings(skin = 60, brighten = 0))
            val ruddy = render(portrait, BeautySettings(ruddy = 60))
            val full = render(portrait, BeautySettings(skin = 60, brighten = 50, ruddy = 60, temperature = 30))

            runOnGl(glThread) { pass.updateSkinMask(halfMask, identity) }
            val baseCard = render(card, BeautySettings())
            val smooth30 = render(card, BeautySettings(skin = 30, brighten = 0))
            val smooth60 = render(card, BeautySettings(skin = 60, brighten = 0))
            val whitenCard = render(card, BeautySettings(brighten = 60))
            val ruddyCard = render(card, BeautySettings(ruddy = 60))
            val warm = render(card, BeautySettings(temperature = 60))
            val cool = render(card, BeautySettings(temperature = -60))
            runOnGl(glThread) { pass.updateSkinMask(halfMask, flipX) }
            val flipped = render(card, BeautySettings(brighten = 60))
            runOnGl(glThread) { pass.updateSkinMask(null) }
            val cleared = render(card, BeautySettings(brighten = 60))

            val baseLum = metrics(base, cheek).lum
            val whitenLum = metrics(whiten, cheek).lum
            val baseVar = metrics(base, faceBox).variance
            val smoothVar = metrics(smooth, faceBox).variance
            val cheekVar = metrics(base, cheek).variance
            val smoothCheekVar = metrics(smooth, cheek).variance
            val baseRb = metrics(base, cheek).rb
            val ruddyRb = metrics(ruddy, cheek).rb
            val chartBase = metrics(baseCard, leftSkin).variance
            val chart30 = metrics(smooth30, leftSkin).variance
            val chart60 = metrics(smooth60, leftSkin).variance
            val neutralBase = metrics(baseCard, neutral).rb
            val warmRb = metrics(warm, neutral).rb
            val coolRb = metrics(cool, neutral).rb
            val leftEyeDiff = difference(base, smooth, leftEye)
            val rightEyeDiff = difference(base, smooth, rightEye)
            val teethDiff = difference(base, smooth, teeth)
            val backgroundDiff = difference(base, whiten, background)
            val clip = metrics(whitenCard, highlight).clipped
            val leftWhiten = metrics(whitenCard, leftSkin).lum - metrics(baseCard, leftSkin).lum
            val flippedRight = metrics(flipped, rightSkin).lum - metrics(baseCard, rightSkin).lum
            val clearedLeft = metrics(cleared, leftSkin).lum - metrics(baseCard, leftSkin).lum
            fun line(format: String, vararg args: Any) {
                report.append(String.format(Locale.US, format + "%n", *args))
            }
            line("WHITEN cheek %.2f → %.2f (%+.2f); background mean absolute RGB change %.3f; highlight clip %.3f",
                baseLum, whitenLum, whitenLum - baseLum, backgroundDiff, clip)
            line("SMOOTH face variance %.2f → %.2f (%+.2f%%); cheek %.2f → %.2f; card 0/30/60 %.2f → %.2f → %.2f",
                baseVar, smoothVar, 100 * (smoothVar / baseVar - 1), cheekVar, smoothCheekVar, chartBase, chart30, chart60)
            line("PROTECT smooth left eye/right eye/teeth mean absolute RGB change %.3f/%.3f/%.3f; card masked-out %.3f",
                leftEyeDiff, rightEyeDiff, teethDiff, difference(baseCard, smooth60, rightSkin))
            line("RUDDY cheek R/B %.5f → %.5f (%+.5f); card masked-out %.3f", baseRb, ruddyRb,
                ruddyRb - baseRb, difference(baseCard, ruddyCard, rightSkin))
            line("TEMPERATURE neutral card R/B cold/zero/warm %.5f / %.5f / %.5f", coolRb, neutralBase, warmRb)
            line("MASK normal left whitening %+.2f; flipped right %+.2f; cleared left %+.2f", leftWhiten, flippedRight, clearedLeft)
            line("FULL cheek lum %.2f R/B %.5f; frames=%d LUT=%d GL=%d LUT errors=%d degraded=%b maskUploads=%d",
                metrics(full, cheek).lum, metrics(full, cheek).rb, MtRtPassthrough.framesRendered,
                MtRtPassthrough.kernelRenders, MtRtPassthrough.glErrors, MtRtPassthrough.kernelErrors,
                MtRtPassthrough.degraded, MtRtPassthrough.maskInjects)
            Log.i(TAG, report.toString())
            inst.sendStatus(0, android.os.Bundle().apply { putString("quantification", report.toString()) })

            val failures = mutableListOf<String>()
            fun verify(ok: Boolean, message: String) { if (!ok) failures.add(message) }
            verify(whitenLum - baseLum > 0.5 && whitenLum - baseLum < 20, "美白脸颊亮度变化异常")
            verify(backgroundDiff < 1 && clip == 0.0, "美白影响背景或造成高光截断")
            verify(smoothVar < baseVar * 0.9, "磨皮全脸方差未超过原 10% 门槛")
            verify(chart60 < chartBase * 0.9 && chart60 < chart30 && chart30 < chartBase,
                "磨皮强度未随滑杆单调降低肤区纹理")
            verify(leftEyeDiff < 3 && rightEyeDiff < 3 && teethDiff < 3 && difference(baseCard, smooth60, rightSkin) < 1,
                "磨皮影响五官或蒙版外纹理")
            verify(ruddyRb - baseRb > 0.001 && difference(baseCard, ruddyCard, rightSkin) < 1,
                "红润未独立起效或影响蒙版外区域")
            verify(warmRb - neutralBase > 0.01 && neutralBase - coolRb > 0.01, "独立色温冷暖均须可测")
            verify(leftWhiten > 0.5 && difference(baseCard, whitenCard, rightSkin) < 1 &&
                flippedRight > 0.5 && difference(baseCard, flipped, leftSkin) < 1 && clearedLeft > 0.5,
                "蒙版 UV、边界或清空失败")
            verify(MtRtPassthrough.glErrors == 0 && MtRtPassthrough.kernelErrors == 0 &&
                !MtRtPassthrough.degraded && MtRtPassthrough.kernelRenders == MtRtPassthrough.framesRendered,
                "GL 或 LUT 失败")
            assertTrue(failures.joinToString("；"), failures.isEmpty())
        } finally {
            runOnGl(glThread) {
                pass.release()
                eglRef.get()?.let { (display, context, surface) ->
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(display, surface)
                    EGL14.eglDestroyContext(display, context)
                    EGL14.eglTerminate(display)
                }
            }
            glThread.quitSafely()
            portraitMask.recycle()
            portrait.recycle()
            card.recycle()
            halfMask.recycle()
            val dir = File(app.getExternalFilesDir(null), "mtlab-realtime-beauty")
            dir.mkdirs()
            File(dir, "channel-quantify.txt").writeText(report.toString())
        }
    }

    private fun renderPixels(glThread: HandlerThread, pass: MtRtPassthrough, bitmap: Bitmap,
        settings: BeautySettings, region: com.wltechblog.teleprompter.CheekRegion? = null): ByteBuffer {
        val pixels = ByteBuffer.allocateDirect(W * H * 4)
        runOnGl(glThread) {
            pass.updateBeauty(settings, region)
            val tex = IntArray(1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glGenTextures(1, tex, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            pass.renderFrame2D(tex[0])
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pass.debugOutputFbo())
            GLES20.glReadPixels(0, 0, W, H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            GLES20.glDeleteTextures(1, tex, 0)
        }
        return pixels
    }

    private fun forPixels(box: RectF, use: (Int) -> Unit): Int {
        var count = 0
        for (y in box.top.toInt() until box.bottom.toInt()) for (x in box.left.toInt() until box.right.toInt()) {
            use((y * W + x) * 4)
            count++
        }
        return count
    }

    private fun ByteBuffer.channel(position: Int) = get(position).toInt() and 0xff

    private fun metrics(buffer: ByteBuffer, box: RectF): Metrics {
        var sum = 0.0; var sumSq = 0.0; var sumR = 0.0; var sumB = 0.0; var clipped = 0
        val n = forPixels(box) { i ->
            val r = buffer.channel(i); val g = buffer.channel(i + 1); val b = buffer.channel(i + 2)
            val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
            sum += lum; sumSq += lum * lum; sumR += r; sumB += b
            if (maxOf(r, g, b) == 255) clipped++
        }
        val mean = sum / n
        return Metrics(mean, sumSq / n - mean * mean, (sumR + 1e-6) / (sumB + 1e-6), clipped.toDouble() / n)
    }

    private fun difference(a: ByteBuffer, b: ByteBuffer, box: RectF): Double {
        var diff = 0L
        val count = forPixels(box) { i ->
            for (c in 0..2) diff += kotlin.math.abs(a.channel(i + c) - b.channel(i + c))
        }
        return diff.toDouble() / (3 * count)
    }

    private fun runOnGl(glThread: HandlerThread, block: () -> Unit) {
        val latch = CountDownLatch(1)
        val error = AtomicReference<Throwable?>(null)
        Handler(glThread.looper).post {
            try {
                block()
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                latch.countDown()
            }
        }
        latch.await()
        error.get()?.let { throw it }
    }
}
