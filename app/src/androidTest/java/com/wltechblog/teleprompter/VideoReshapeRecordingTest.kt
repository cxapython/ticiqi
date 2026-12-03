// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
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
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real AVC encoder and production SurfaceProcessor, with a repeatable stand-in for camera frames. */
@SuppressLint("RestrictedApi")
class VideoReshapeRecordingTest {
    // JUnit reflects every method signature even for a single release smoke test.
    private enum class DiagnosticMode { FULL, MATCHED, NATIVE }

    @Test fun classicInDecodedSyntheticMp4() {
        val chart = ClassicFaceChart
        val face = Bitmap.createBitmap(chart.pixels(), chart.SIZE, chart.SIZE, Bitmap.Config.ARGB_8888)
            .apply { density = Bitmap.DENSITY_NONE }
        val dir = File(instrumentation.targetContext.cacheDir, "mtlab-classic-preset").apply { mkdirs() }
        try {
            val samples = chart.profiles.mapIndexed { i, settings ->
                // A drawn chart need not produce face landmarks. This test isolates the skin controls.
                val frame = encode(face, settings, File(dir, "profile-$i.mp4"), requireTracking = false, locateCheeks = { chart.cheeks })
                try { chart.sample(frame::getPixel) } finally { frame.recycle() }
            }
            File(dir, "decoded.txt").writeText(samples.joinToString("\n"))
            chart.verify(samples)
        } finally { face.recycle() }
    }

    @Test fun slimOnlyIsBakedIntoMp4Frames() {
        val portrait = instrumentation.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)!!
        val original = encode(portrait, BeautySettings())
        try {
            val shaped = encode(portrait, BeautySettings(slim = 100))
            try {
                val face = difference(original, shaped, Rect(51, 44, 169, 150))
                val background = difference(original, shaped, Rect(8, 8, 38, 205))
                val result = "Slim only: encoded face difference=$face, background difference=$background"
                Log.i("VideoReshapeTest", result)
                assertTrue(result, face > 2.0 && face > background + 1.2)
            } finally {
                shaped.recycle()
            }
        } finally {
            original.recycle()
            portrait.recycle()
        }
    }

    @Test fun rtSkinAndIndependentTemperatureReachEncodedFrames() = verifyEncodedSkin(mtRt = true)

    @Test fun normalSkinAndIndependentTemperatureReachEncodedFrames() = verifyEncodedSkin(mtRt = false)

    /** Test-owned encoder surface, no Activity or change to the real recording interlock. */
    @Test fun nativeMaskComparedWith5cInDecodedMp4() {
        val fixture=instrumentation.context.assets.open("reshape_portrait.jpg").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val frames=mutableListOf<Bitmap>()
        try {
            val off=encode(fixture,BeautySettings(),mtRt=true,mode=DiagnosticMode.FULL).also(frames::add)
            val settings=BeautySettings(skin=60,brighten=50)
            val a=encode(fixture,settings,mtRt=true,mode=DiagnosticMode.MATCHED).also(frames::add)
            val b=encode(fixture,settings,mtRt=true,mode=DiagnosticMode.NATIVE).also(frames::add)
            val cheek=Rect(83,105,109,128);val bg=Rect(192,30,218,95)
            fun stats(frame:Bitmap):Pair<Double,Double> {
                val values=(cheek.top until cheek.bottom).flatMap { y -> (cheek.left until cheek.right).map { x->Color.red(frame.getPixel(x,y)).toDouble() } }
                val mean=values.average();return mean to values.map { (it-mean)*(it-mean) }.average()
            }
            val (base,var0)=stats(off);val (ma,va)=stats(a);val (mb,vb)=stats(b)
            assertTrue("no whitening: $base/$ma/$mb",minOf(ma,mb)>base+1)
            assertTrue("no smoothing: $var0/$va/$vb",maxOf(va,vb)<var0)
            assertTrue("static mask-chain change",difference(a,b,cheek)<2.0 && difference(a,b,bg)<1.0)
        } finally { LiveAb.cancel();frames.forEach {it.recycle()};fixture.recycle() }
    }

    private fun verifyEncodedSkin(mtRt: Boolean) {
        val portrait = instrumentation.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)!!
        val frames = mutableListOf<Bitmap>()
        try {
            val baseline = encode(portrait, BeautySettings(), mtRt = mtRt).also(frames::add)
            val skin = encode(portrait, BeautySettings(skin = 60, brighten = 60, ruddy = 60), mtRt = mtRt).also(frames::add)
            val cold = encode(portrait, BeautySettings(temperature = -60), mtRt = mtRt).also(frames::add)
            val warm = encode(portrait, BeautySettings(temperature = 60), mtRt = mtRt).also(frames::add)
            val cheek = Rect(83, 105, 109, 128)
            val background = Rect(192, 30, 218, 95)
            fun rgb(frame: Bitmap, box: Rect): DoubleArray {
                val sum = DoubleArray(3)
                for (y in box.top until box.bottom) for (x in box.left until box.right) {
                    val color = frame.getPixel(x, y)
                    sum[0] += Color.red(color).toDouble()
                    sum[1] += Color.green(color).toDouble()
                    sum[2] += Color.blue(color).toDouble()
                }
                return sum.map { it / (box.width() * box.height()) }.toDoubleArray()
            }
            fun brightness(frame: Bitmap) = rgb(frame, cheek).let { 0.2126 * it[0] + 0.7152 * it[1] + 0.0722 * it[2] }
            fun rb(frame: Bitmap) = rgb(frame, background).let { it[0] / it[2] }
            val lift = brightness(skin) - brightness(baseline)
            val farDifference = difference(baseline, skin, background)
            val message = "fixture MP4 rt=$mtRt cheek lift=$lift, skin background RGB diff=$farDifference, " +
                "temperature R/B cold/zero/warm=${rb(cold)}/${rb(baseline)}/${rb(warm)}"
            Log.i("VideoBeautyRecording", message)
            instrumentation.sendStatus(0, android.os.Bundle().apply { putString("recording", message) })
            assertTrue(message, lift > 1 && farDifference < 4 &&
                rb(cold) < rb(baseline) - 0.01 && rb(warm) > rb(baseline) + 0.01)
        } finally {
            frames.forEach(Bitmap::recycle)
            portrait.recycle()
        }
    }

    @Test fun detailedAdjustmentsAndNaturalPresetAreBakedIntoMp4() {
        val portrait = instrumentation.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)!!
        val original = try { encode(portrait, BeautySettings()) } catch (error: Throwable) {
            portrait.recycle()
            throw error
        }
        try {
            val loneControls = listOf(
                Triple("nose", BeautySettings(nose = 100), Rect(89, 100, 133, 126)),
                Triple("chin", BeautySettings(chin = -100), Rect(82, 139, 145, 177)),
                Triple("jaw", BeautySettings(jaw = 100), Rect(60, 117, 160, 172)),
                Triple("natural", BeautySettings.Natural, Rect(60, 60, 164, 163))
            )
            for ((label, settings, region) in loneControls) {
                val frame = encode(portrait, settings)
                try {
                    val effect = difference(original, frame, region)
                    val background = difference(original, frame, Rect(6, 62, 37, 170))
                    val message = "$label MP4: region difference=$effect, far background=$background"
                    Log.i("VideoReshapeTest", message)
                    assertTrue(message, effect > 1.2 && (label == "natural" || effect > background + 0.9))
                } finally { frame.recycle() }
            }
        } finally {
            original.recycle()
            portrait.recycle()
        }
    }

    @Test fun eyesOnlyAreBakedIntoMp4AtIndependentLevels() {
        val portrait = instrumentation.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)!!
        val frames = mutableListOf<Bitmap>()
        try {
            val export = InstrumentationRegistry.getArguments().getString("export_eye_test") == "true"
            for (level in listOf(0, 50, 100)) {
                val artifact = if (export) File(instrumentation.targetContext.cacheDir, "eye-test-$level.mp4") else null
                frames.add(encode(portrait, BeautySettings(eyes = level), artifact))
            }
            val (off, half, full) = frames
            val leftEye = Rect(69, 82, 112, 113)
            val rightEye = Rect(114, 82, 158, 113)
            val mouth = Rect(76, 126, 147, 163)
            val background = Rect(6, 8, 36, 205)
            val nonEye = maxOf(difference(off, full, mouth), difference(off, full, background))
            for (eye in listOf(leftEye, rightEye)) {
                val weak = difference(off, half, eye)
                val strong = difference(off, full, eye)
                val result = "Eyes only ($eye): MP4 differences for 50=$weak, 100=$strong, outside=$nonEye"
                Log.i("VideoReshapeTest", result)
                assertTrue(result, weak > nonEye + 1.0 && strong > weak + 1.0 && strong > 4.0)
            }
        } finally {
            frames.forEach(Bitmap::recycle)
            portrait.recycle()
        }
    }

    @Test fun faceWithGlassesReportsAnOutlineWithoutDrawingItIntoTheSharedCameraOutput() {
        val portrait = instrumentation.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)!!
        val glasses = withSimulatedGlasses(portrait)
        portrait.recycle()
        val frame = try { encode(glasses, BeautySettings(forehead = 100), checkGuide = true) } finally { glasses.recycle() }
        try {
            val count = (0 until SIDE).sumOf { y ->
                (0 until SIDE).count { x ->
                    val c = frame.getPixel(x, y)
                    isGuidePixel(Color.red(c), Color.green(c), Color.blue(c))
                }
            }
            assertTrue("Guide leaked into the encoded MP4: $count pixels", count < 5)
        } finally {
            frame.recycle()
        }
    }

    /** The same public sample, with clear lenses and glare; no personal camera frames needed. */
    private fun withSimulatedGlasses(source: Bitmap): Bitmap = source.copy(Bitmap.Config.ARGB_8888, true).apply {
        val canvas = Canvas(this)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(38, 32, 36)
            style = Paint.Style.STROKE
            strokeWidth = 3.0f
        }
        canvas.drawRoundRect(65f, 79f, 109f, 111f, 10f, 10f, rim)
        canvas.drawRoundRect(114f, 78f, 161f, 110f, 10f, 10f, rim)
        canvas.drawLine(109f, 90f, 114f, 89f, rim)
        val glare = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(100, 253, 251, 245)
            strokeWidth = 6f
        }
        canvas.drawLine(76f, 91f, 92f, 82f, glare)
        canvas.drawLine(126f, 90f, 143f, 81f, glare)
    }

    private fun isGuidePixel(r: Int, g: Int, b: Int) = r in 55..147 && g >= 212 && b >= 212 && g - r > 80

    private fun difference(a: Bitmap, b: Bitmap, rect: Rect): Double {
        var total = 0L
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            total += abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) + abs(Color.blue(p) - Color.blue(q))
        }
        return total.toDouble() / (3 * rect.width() * rect.height())
    }

    @Suppress("DEPRECATION") // The app supports API 24; the Context constructor arrived in API 31.
    private fun encode(
        photo: Bitmap, settings: BeautySettings, artifact: File? = null, checkGuide: Boolean = false,
        mtRt: Boolean = false, mode:DiagnosticMode?=null, requireTracking: Boolean = true,
        locateCheeks: (FaceGeometry?) -> CheekRegion? = CheekRegion.Companion::from
    ): Bitmap {
        val context = instrumentation.targetContext
        val recording = File.createTempFile("reshape", ".mp4", context.cacheDir)
        val recorder = MediaRecorder()
        val faceFound = AtomicBoolean()
        val warmTracking = requireTracking && settings.reshapes && !checkGuide
        val guidePoints = AtomicReference<FloatArray>()
        val guideHidden = CountDownLatch(1)
        try {
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setOutputFile(recording.absolutePath)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setVideoSize(SIDE, SIDE)
            recorder.setVideoFrameRate(20)
            recorder.setVideoEncodingBitRate(1_000_000)
            recorder.prepare()
            val output = TestOutput(recorder.surface, CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE)
            val error = AtomicReference<Throwable>()
            val ready = CountDownLatch(1)
            val processor = VideoBeautyProcessor(context, settings, { ready.countDown() }, { _, e -> error.set(e) },
                { _, e -> error.set(e) }, { _, status ->
                    faceFound.set(status == VideoBeautyProcessor.FaceStatus.FOUND)
                }, { _, points ->
                    if (points != null) guidePoints.set(points)
                    else if (guidePoints.get() != null) guideHidden.countDown()
                }, onMtError = { _, e -> if (mtRt) error.set(e) }, mtEnabled = mtRt, mtRtPassthrough = mtRt, locateCheeks = locateCheeks)
            val frameByMarker=mutableMapOf<Int,LiveAb.Frame>();var marker=0
            if(mode!=null) LiveAb.select(processor, LiveAb.Mode.valueOf(mode.name))
            if (warmTracking || checkGuide) processor.updateSettings(settings, editing = true, showOutline = checkGuide)
            val camera = Proxy.newProxyInstance(CameraInternal::class.java.classLoader,
                arrayOf(CameraInternal::class.java)) { _, method, _ ->
                throw AssertionError("SurfaceRequest should not query the test camera: ${method.name}")
            } as CameraInternal
            val request = SurfaceRequest(TEST_SIZE, camera) {}
            request.updateTransformationInfo(SurfaceRequest.TransformationInfo.of(
                Rect(0, 0, SIDE, SIDE), 0, Surface.ROTATION_0, false, Matrix(), false
            ))
            try {
                processor.onOutputSurface(output)
                processor.onInputSurface(request)
                val input = request.deferrableSurface.surface.get(5, TimeUnit.SECONDS)
                recorder.start()
                fun postFrame() {
                    val canvas = input.lockCanvas(null)
                    val previousPts=if(mode!=null) LiveAb.latest?.pts else null
                    try {
                        canvas.drawBitmap(photo, 0f, 0f, null)
                        if(mode!=null){ marker++;val paint=Paint()
                            for(i in 0..7){paint.color=if(marker and (1 shl i)!=0) Color.WHITE else Color.BLACK
                                canvas.drawRect(8f*i,0f,8f*(i+1),12f,paint)} }
                    } finally { input.unlockCanvasAndPost(canvas) }
                    error.get()?.let { throw AssertionError("Beauty processor failed", it) }
                    if(mode!=null){
                        val end=SystemClock.uptimeMillis()+2000
                        while(LiveAb.latest?.pts==previousPts && SystemClock.uptimeMillis()<end)Thread.sleep(2)
                        val f=checkNotNull(LiveAb.latest);check(f.pts!=previousPts && f.run.owner.get()===processor && f.mode.name==mode.name && f.valid && !f.restore)
                        frameByMarker[marker]=f
                    }
                    SystemClock.sleep(50)
                }
                // The first inference is asynchronous. Compare fully tracked recordings, not arbitrary
                // points during model startup or the renderer's gain ramp, especially on a busy phone.
                if (warmTracking) {
                    val deadline = SystemClock.elapsedRealtime() + 8000
                    var consecutive = 0
                    while (consecutive < 12 && SystemClock.elapsedRealtime() < deadline) {
                        postFrame()
                        consecutive = if (faceFound.get()) consecutive + 1 else 0
                    }
                    assertEquals("Tracking did not stabilize before recording comparison", 12, consecutive)
                    processor.updateSettings(settings) // sample under normal recording settings
                }
                repeat(if (checkGuide) 58 else 46) { frameIndex ->
                    if (checkGuide && frameIndex == 44) {
                        assertTrue("Tracking status did not report the detected face", faceFound.get())
                        val points = checkNotNull(guidePoints.get()) { "No outline sent to the UI" }
                        assertTrue("Unexpected sensor coordinates: ${points.toList()}",
                            points.size == FaceGeometry.outlineIndices.size * 2 &&
                                points[0] in 85f..135f && points[1] in 45f..88f &&
                                points[12] in 85f..155f && points[13] in 140f..192f)
                        processor.updateSettings(settings, editing = true, showOutline = false)
                    }
                    postFrame()
                }
                assertTrue("No output frame", ready.await(1, TimeUnit.SECONDS))
                if (checkGuide) assertTrue("The guide stayed visible after toggling it off", guideHidden.await(1, TimeUnit.SECONDS))
            } finally {
                request.deferrableSurface.close()
                processor.close()
                assertTrue("Output not released", output.closed.await(5, TimeUnit.SECONDS))
            }
            recorder.stop()
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(recording.absolutePath)
                val durationMs = requireNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
                // For the outline test inspect a frame *before* the UI guide was switched off.
                val sampleUs = if (mode!=null || warmTracking) (durationMs - 200).coerceAtLeast(0) * 1000L else 1_750_000L
                val frame = reader.getFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST)
                assertNotNull("Couldn't decode the recorded frame", frame)
                if(mode!=null){
                    val decoded=checkNotNull(frame);val id=(0..7).sumOf { if(Color.red(decoded.getPixel(it*8+4,6))>128) 1 shl it else 0 }
                    val f=frameByMarker.getValue(id);check(f.rtTex>0 && f.lutApplied && f.nativeFaces>0)
                    if(mode != DiagnosticMode.FULL)check(f.maskOn && f.maskSourcePts>0)
                    if(mode==DiagnosticMode.NATIVE)check(f.nativeCleared && f.nativeSubmitted>0 && f.nativeSubmitted!=f.skinTex)
                }
                artifact?.let { recording.copyTo(it, overwrite = true) }
                return frame!!
            } finally {
                reader.release()
            }
        } finally {
            recorder.release()
            recording.delete()
        }
    }

    private class TestOutput(private val surface: Surface, private val target: Int) : SurfaceOutput {
        val closed = CountDownLatch(1)
        override fun getSurface(executor: Executor, listener: Consumer<SurfaceOutput.Event>) = surface
        override fun getTargets() = target
        override fun getSize(): Size = TEST_SIZE
        override fun close() = closed.countDown()
        override fun updateTransformMatrix(updated: FloatArray, original: FloatArray) = original.copyInto(updated).let { Unit }
    }

    private companion object {
        const val SIDE = 224
        val TEST_SIZE = Size(SIDE, SIDE)
        val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    }
}
