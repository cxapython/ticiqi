// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.media.ImageReader
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.DynamicRange
import androidx.camera.core.processing.OpenGlRenderer
import androidx.camera.core.processing.ShaderProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@SuppressLint("RestrictedApi")
class VideoReshapeTest {
    @Test fun eachSliderWarpsOnlyItsOwnRegion() = withTexture { renderer, warp, input ->
        val pixels = IntArray(SIDE * SIDE) { i -> Color.rgb(i % SIDE, i / SIDE, 127) }
        val grid = Bitmap.createBitmap(pixels, SIDE, SIDE, Bitmap.Config.ARGB_8888)
        input.post { it.drawBitmap(grid, 0f, 0f, null) }
        grid.recycle()
        val uv = input.upright(0)
        fun snapshot(geometry: FaceGeometry?, settings: BeautySettings): Bitmap {
            warp.apply(geometry, settings, 1f)
            return renderer.snapshot(size, uv)
        }
        val original = snapshot(face, BeautySettings())
        val slim = snapshot(face, BeautySettings(slim = 100))
        val eyes = snapshot(face, BeautySettings(eyes = 100))
        val forehead = snapshot(face, BeautySettings(forehead = 100))
        val protectedForehead = snapshot(face.copy(foreheadGain = 0f), BeautySettings(forehead = 100))
        val closedEyes = snapshot(face.copy(eyeGains = FacePoint(0f, 0f)), BeautySettings(eyes = 100))
        val missing = snapshot(null, BeautySettings(slim = 100, eyes = 100, forehead = 100))
        fun pixel(bitmap: Bitmap, x: Float, y: Float) = bitmap.getPixel((x * SIDE).toInt(), (y * SIDE).toInt())
        try {
            // Inverse mapping: at the left cheek, the slimmer output samples further left.
            assertTrue(Color.red(pixel(slim, 0.25f, 0.56f)) < Color.red(pixel(original, 0.25f, 0.56f)) - 4)
            assertTrue(Color.red(pixel(slim, 0.75f, 0.56f)) > Color.red(pixel(original, 0.75f, 0.56f)) + 4)
            assertEquals(pixel(original, 0.50f, 0.22f), pixel(slim, 0.50f, 0.22f))
            assertTrue(Color.red(pixel(slim, 0.31f, 0.70f)) < Color.red(pixel(original, 0.31f, 0.70f)) - 5)
            assertEquals(pixel(original, 0.50f, 0.61f), pixel(slim, 0.50f, 0.61f))
            assertTrue("Bangs should suppress the forehead warp", original.sameAs(protectedForehead))
            assertTrue("Closed eyes are not enlarged", original.sameAs(closedEyes))
            // Enlarging each eye samples closer to its centre on the right of the eye.
            for (x in listOf(0.43f, 0.65f)) {
                assertTrue(Color.red(pixel(eyes, x, 0.41f)) < Color.red(pixel(original, x, 0.41f)) - 3)
            }
            assertEquals(pixel(original, 0.25f, 0.56f), pixel(eyes, 0.25f, 0.56f))
            // The forehead moves down; the brow/nose and background don't move.
            assertTrue(Color.green(pixel(forehead, 0.50f, 0.22f)) < Color.green(pixel(original, 0.50f, 0.22f)) - 4)
            assertEquals(pixel(original, 0.50f, 0.41f), pixel(forehead, 0.50f, 0.41f))
            for (bitmap in listOf(slim, eyes, forehead)) {
                assertEquals(pixel(original, 0.05f, 0.05f), pixel(bitmap, 0.05f, 0.05f))
            }
            assertTrue("No face should leave the whole frame unchanged", original.sameAs(missing))
        } finally {
            listOf(original, slim, eyes, forehead, missing, protectedForehead, closedEyes).forEach(Bitmap::recycle)
        }
    }

    @Test fun slimSliderMovesBothVisibleContoursInwardByItsLevel() = withTexture { renderer, warp, input ->
        val outline = Bitmap.createBitmap(IntArray(SIDE * SIDE) { i ->
            val x = (i % SIDE + 0.5f) / SIDE
            val y = (i / SIDE + 0.5f) / SIDE
            val left = 0.25f + 0.06f * ((y - 0.56f) / 0.14f).coerceIn(0f, 1f)
            if (x >= left && x <= 1f - left) Color.WHITE else Color.BLACK
        }, SIDE, SIDE, Bitmap.Config.ARGB_8888)
        try {
            input.post { it.drawBitmap(outline, 0f, 0f, null) }
        } finally {
            outline.recycle()
        }
        val uv = input.upright(0)
        fun measure(level: Int): List<IntRange> {
            warp.apply(face, BeautySettings(slim = level), 1f)
            val frame = renderer.snapshot(size, uv)
            return try {
                listOf(0.35f, 0.56f, 0.70f).map { y ->
                    val bright = (0 until SIDE).filter { x ->
                        Color.red(frame.getPixel(x, (y * SIDE).toInt())) >= 128
                    }
                    assertTrue("Expected one continuous contour at y=$y: $bright",
                        bright.isNotEmpty() && bright.size == bright.last() - bright.first() + 1)
                    bright.first()..bright.last()
                }
            } finally {
                frame.recycle()
            }
        }
        val off = measure(0)
        val half = measure(50)
        val full = measure(100)
        assertEquals(off[0], half[0])
        assertEquals(off[0], full[0])
        for (row in 1..2) {
            val leftAtHalf = half[row].first - off[row].first
            val rightAtHalf = off[row].last - half[row].last
            val leftAtFull = full[row].first - off[row].first
            val rightAtFull = off[row].last - full[row].last
            val ratio = (leftAtFull + rightAtFull).toDouble() / (off[row].last - off[row].first + 1)
            val result = "${if (row == 1) "Cheek" else "Jaw"}: 0=${off[row]}, 50=${half[row]}, 100=${full[row]}"
            Log.i("VideoReshapeTest", result)
            assertTrue(result, leftAtFull >= 8 && rightAtFull >= 8 && ratio in 0.15..0.35)
            assertTrue(result, leftAtHalf in 1 until leftAtFull && rightAtHalf in 1 until rightAtFull)
        }
    }

    @Test fun eyeSliderEnlargesBothEyeOpeningsInsteadOfJustTheCenter() = withTexture { renderer, warp, input ->
        val opening = Bitmap.createBitmap(IntArray(SIDE * SIDE) { i ->
            val x = (i % SIDE + 0.5f) / SIDE
            val y = (i / SIDE + 0.5f) / SIDE
            val dx = minOf(kotlin.math.abs(x - face.eye0.x), kotlin.math.abs(x - face.eye1.x)) / 0.055f
            val dy = (y - face.eye0.y) / 0.033f
            if (dx * dx + dy * dy <= 1f) Color.WHITE else Color.BLACK
        }, SIDE, SIDE, Bitmap.Config.ARGB_8888)
        try {
            input.post { it.drawBitmap(opening, 0f, 0f, null) }
        } finally {
            opening.recycle()
        }
        val uv = input.upright(0)
        fun measure(level: Int): List<Pair<Int, Int>> {
            warp.apply(face, BeautySettings(eyes = level), 1f)
            val frame = renderer.snapshot(size, uv)
            return try {
                listOf(face.eye0, face.eye1).map { eye ->
                    val x = (eye.x * SIDE).toInt()
                    val y = (eye.y * SIDE).toInt()
                    val half = (0.10f * SIDE).toInt()
                    val width = (x - half..x + half).count { Color.red(frame.getPixel(it, y)) >= 128 }
                    val height = (0 until SIDE).count { Color.red(frame.getPixel(x, it)) >= 128 }
                    width to height
                }
            } finally {
                frame.recycle()
            }
        }
        val off = measure(0)
        val half = measure(50)
        val full = measure(100)
        val result = "Eye openings (width x height): 0=$off, 50=$half, 100=$full"
        Log.i("VideoReshapeTest", result)
        for (i in off.indices) {
            assertTrue(result, half[i].first in (off[i].first + 3) until full[i].first)
            assertTrue(result, half[i].second in (off[i].second + 3) until full[i].second)
            assertTrue(result, full[i].first >= 32 && full[i].second >= 21)
        }
    }

    @Test fun noseChinAndJawAreLocalIndependentControls() = withTexture { renderer, warp, input ->
        val grid = Bitmap.createBitmap(IntArray(SIDE * SIDE) { i -> Color.rgb(i % SIDE, i / SIDE, 127) },
            SIDE, SIDE, Bitmap.Config.ARGB_8888)
        try { input.post { it.drawBitmap(grid, 0f, 0f, null) } } finally { grid.recycle() }
        val geometry = face.copy(details = FaceDetails(FacePoint(0.50f, 0.52f), FacePoint(0.07f, 0.07f),
            FacePoint(0.50f, 0.63f), FacePoint(0.50f, 0.78f)))
        val uv = input.upright(0)
        fun sample(settings: BeautySettings, geometryForFrame: FaceGeometry? = geometry): Bitmap {
            warp.apply(geometryForFrame, settings, 1f)
            return renderer.snapshot(size, uv)
        }
        val original = sample(BeautySettings())
        val nose = sample(BeautySettings(nose = 100))
        val shorter = sample(BeautySettings(chin = -100))
        val longer = sample(BeautySettings(chin = 100))
        val jaw = sample(BeautySettings(jaw = 100))
        val missing = sample(BeautySettings(nose = 100, chin = 100, jaw = 100), null)
        fun at(bitmap: Bitmap, x: Float, y: Float) = bitmap.getPixel((x * SIDE).toInt(), (y * SIDE).toInt())
        fun redDiff(bitmap: Bitmap, x: Float, y: Float) = Color.red(at(bitmap, x, y)) - Color.red(at(original, x, y))
        fun greenDiff(bitmap: Bitmap, x: Float, y: Float) = Color.green(at(bitmap, x, y)) - Color.green(at(original, x, y))
        try {
            assertTrue("Left and right nose wings converge", redDiff(nose, 0.45f, 0.52f) <= -3 && redDiff(nose, 0.55f, 0.52f) >= 3)
            assertTrue("Signed chin slider displaces in opposite directions",
                greenDiff(shorter, 0.50f, 0.78f) >= 3 && greenDiff(longer, 0.50f, 0.78f) <= -3)
            assertTrue("Left and right lower jaw converge", redDiff(jaw, 0.34f, 0.70f) <= -4 && redDiff(jaw, 0.66f, 0.70f) >= 4)
            for (bitmap in listOf(nose, shorter, longer, jaw)) {
                for ((x, y) in listOf(0.49f to 0.61f, 0.39f to 0.41f, 0.25f to 0.55f, 0.05f to 0.10f)) {
                    assertEquals("Mouth, eyes, cheeks and far background stay anchored: $x,$y", at(original, x, y), at(bitmap, x, y))
                }
            }
            assertTrue("No shape changes without a tracked face", original.sameAs(missing))
        } finally {
            listOf(original, nose, shorter, longer, jaw, missing).forEach(Bitmap::recycle)
        }
    }

    @Test fun brighteningCanBeUsedWithoutSmoothing() = withTexture(adjustableSkin = true) { renderer, warp, input ->
        val warm = Color.rgb(159, 112, 92)
        val stripes = Bitmap.createBitmap(IntArray(SIDE * SIDE) { i ->
            if (i % SIDE < SIDE / 2 && i % 2 == 0) Color.rgb(183, 136, 116) else warm
        }, SIDE, SIDE, Bitmap.Config.ARGB_8888)
        try { input.post { it.drawBitmap(stripes, 0f, 0f, null) } } finally { stripes.recycle() }
        val uv = input.upright(0)
        fun sample(settings: BeautySettings): Bitmap {
            warp.apply(null, settings, 0f)
            return renderer.snapshot(size, uv)
        }
        val original = sample(BeautySettings())
        val smooth = sample(BeautySettings(skin = 100, brighten = 0))
        val bright = sample(BeautySettings(brighten = 100))
        fun contrast(bitmap: Bitmap) = kotlin.math.abs(Color.red(bitmap.getPixel(50, 80)) - Color.red(bitmap.getPixel(51, 80)))
        try {
            assertEquals("Smoothing shouldn't brighten flat skin", original.getPixel(170, 80), smooth.getPixel(170, 80))
            assertTrue("Smoothing reduces fine contrast", contrast(smooth) < contrast(original) - 3)
            assertTrue("Brightness changes the skin midtone", Color.red(bright.getPixel(170, 80)) >= Color.red(original.getPixel(170, 80)) + 10)
            assertTrue("Brightness by itself preserves texture", contrast(bright) > contrast(smooth) + 3)
        } finally {
            listOf(original, smooth, bright).forEach(Bitmap::recycle)
        }
    }

    @Test fun textureWithNativeFrontCameraRotationAndMirrorStillSuppliesUprightFaces() = withTexture { renderer, warp, input ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val photo = instrumentation.context.assets.open("reshape_portrait_wakata.jpg").use(BitmapFactory::decodeStream)!!
        val trackerError = AtomicReference<Throwable>()
        val tracker = FaceTracker(instrumentation.targetContext, trackerError::set)
        // RMX3350 portrait front camera: sensor=270°, producer transform also mirrors.
        try {
            input.post {
                it.rotate(-270f, SIDE / 2f, SIDE / 2f)
                it.drawBitmap(photo, 0f, 0f, null)
            }
            warp.rawFrame(true)
            val canvasOrigin = input.textureMatrix()
            val inverseGlFlip = bitmapToBufferMatrix(0)
            val native = cameraTextureOrientation(270, mirrored = true)
            val nativeToCanvas = FloatArray(16).also { Matrix.multiplyMM(it, 0, inverseGlFlip, 0, native, 0) }
            val source = FloatArray(16).also { Matrix.multiplyMM(it, 0, canvasOrigin, 0, nativeToCanvas, 0) }
            val corrected = CameraTextureTransform(270, mirrored = true).apply { update(source) }
            val aligned = corrected.upright(270)
            val old = FloatArray(16).also {
                Matrix.multiplyMM(it, 0, source, 0, bitmapToBufferMatrix(270), 0)
            }
            val baseline = input.upright(270)
            for (i in aligned.indices) assertEquals(baseline[i], aligned[i], 0.0001f)
            val sample = renderer.snapshot(size, aligned)
            val reference = renderer.snapshot(size, baseline)
            val incorrect = renderer.snapshot(size, old)
            try {
                assertEquals(reference.getPixel(SIDE / 2, SIDE / 2), sample.getPixel(SIDE / 2, SIDE / 2))
                assertTrue("The old transform unexpectedly matched the upright frame", !incorrect.sameAs(sample))
            } finally {
                incorrect.recycle()
                reference.recycle()
                sample.recycle()
            }
            val time = SystemClock.uptimeMillis()
            tracker.submit(renderer.snapshot(size, aligned), aligned, 1f, 1f, time, 1, outlineEnabled = true)
            val deadline = time + 7_000L
            while (tracker.latest == null && SystemClock.uptimeMillis() < deadline) {
                trackerError.get()?.let { throw AssertionError("Face inference failed", it) }
                SystemClock.sleep(15)
            }
            val result = checkNotNull(tracker.latest) { "No face result" }
            assertNotNull("Expected landmarks from the corrected front-camera texture", result.geometry)
            val (head, chin) = listOf(result.outline.first(), result.outline[6])
            val contour = floatArrayOf(head.x, head.y, chin.x, chin.y)
            assertTrue(corrected.mapToBuffer(contour, SIDE, SIDE))
            assertTrue("Expected top of the face to map right of the chin in the raw rotated buffer: ${contour.toList()}",
                contour[0] - contour[2] > 50f && kotlin.math.abs(contour[1] - contour[3]) < 45f)
        } finally {
            warp.rawFrame(false)
            tracker.close()
            photo.recycle()
        }
    }

    @Test fun landmarkModelMapsRotatedCameraTextureAndClearsWhenFaceLeaves() = withTexture { renderer, warp, input ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val photo = instrumentation.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)!!
        val error = AtomicReference<Throwable>()
        val tracker = FaceTracker(instrumentation.targetContext, error::set)
        fun await(time: Long): FaceGeometry? {
            val until = SystemClock.uptimeMillis() + 8_000L
            while (SystemClock.uptimeMillis() < until) {
                error.get()?.let { throw AssertionError("Model initialization or inference failed", it) }
                tracker.latest?.takeIf { it.timeMs == time }?.let { return it.geometry }
                SystemClock.sleep(15)
            }
            throw AssertionError("No model result")
        }
        try {
            // Simulate a camera sensor buffer that must be rotated 90 degrees to be upright.
            input.post {
                it.rotate(-90f, SIDE / 2f, SIDE / 2f)
                it.drawBitmap(photo, 0f, 0f, null)
            }
            val matrix = input.upright(90)
            warp.rawFrame(true)
            val time = SystemClock.uptimeMillis()
            tracker.submit(renderer.snapshot(size, matrix), matrix, 1f, 1f, time, 1)
            val geometry = await(time)
            assertNotNull("Expected face in rotated texture", geometry)
            assertTrue("The face-down axis should map to increasing texture X: $geometry", geometry!!.down.x > 0.9f)
            // Exercise the bundled mask model and the exact UV transform on the rotated portrait.
            // This portrait has a fringe across the left/center forehead.
            val uprightPhoto = renderer.snapshot(size, matrix)
            try {
                BitmapImageBuilder(uprightPhoto).build().use { mpImage ->
                    ForeheadSegmenter(instrumentation.targetContext).use { hair ->
                        val guide = hair.measure(mpImage, matrix, 1f, 1f, time, geometry)
                        assertTrue("Expected fringe protection from the hair mask: $guide", guide.gain < 0.55f)
                    }
                }
            } finally {
                uprightPhoto.recycle()
            }
            assertTrue("Wait for completed inference", waitForIdle(tracker))
            input.post { it.drawColor(Color.GRAY) }
            val next = SystemClock.uptimeMillis().coerceAtLeast(time + 1)
            tracker.submit(renderer.snapshot(size, matrix), matrix, 1f, 1f, next, 1)
            assertNull("No landmarks should persist on a blank frame", await(next))
            warp.rawFrame(false)
        } finally {
            tracker.close()
            photo.recycle()
        }
    }

    private fun waitForIdle(tracker: FaceTracker): Boolean {
        repeat(100) {
            if (tracker.wantsFrame()) return true
            SystemClock.sleep(10)
        }
        return false
    }

    /** Read-only except for temporarily selecting units; restore GL_ACTIVE_TEXTURE before draw. */
    private fun samplerState(): String {
        fun get(key: Int) = IntArray(1).also { GLES20.glGetIntegerv(key, it, 0) }[0]
        val p = get(GLES20.GL_CURRENT_PROGRAM)
        fun program(key: Int) = IntArray(1).also { GLES20.glGetProgramiv(p, key, it, 0) }[0]
        val active = get(GLES20.GL_ACTIVE_TEXTURE)
        val units = sortedSetOf(0, 1, 2)
        val samplers = (0 until program(GLES20.GL_ACTIVE_UNIFORMS)).mapNotNull { i ->
            val type = IntArray(1)
            val name = GLES20.glGetActiveUniform(p, i, IntArray(1), 0, type, 0)
            if (type[0] != GLES20.GL_SAMPLER_2D && type[0] != 0x8D66) return@mapNotNull null
            val loc = GLES20.glGetUniformLocation(p, name)
            val unit = IntArray(1).also { GLES20.glGetUniformiv(p, loc, it, 0) }[0]
            units.add(unit)
            "$name:${type[0].toString(16)}@$loc=$unit"
        }
        val bindings = try { units.map { unit ->
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
            "$unit:oes=${get(0x8D67)},2d=${get(GLES20.GL_TEXTURE_BINDING_2D)}"
        } } finally { GLES20.glActiveTexture(active) }
        return "program=$p linked=${program(GLES20.GL_LINK_STATUS)} active=${active-GLES20.GL_TEXTURE0} samplers=$samplers bindings=$bindings"
    }

    /** Same Canvas -> SurfaceTexture -> EGL window as NORMAL. No model, M3 or encoder.
     * Compare the very first window draw (no snapshot yet) to raw FBO and reused window. */
    @Test fun normalOesFirstDrawAndTrackingSnapshot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val sourceRed = 202
        val failures = mutableListOf<String>()
        for (path in listOf("stock", "beauty-no-mask", "mixed-min", "normal")) {
            val renderer = OpenGlRenderer()
            var cameraSampler: String? = null
            val full = path == "normal" || path == "mixed-min"
            renderer.init(DynamicRange.SDR, if (path == "stock") ShaderProvider.DEFAULT else object : ShaderProvider {
                override fun createFragmentShader(sampler: String, coord: String): String {
                    cameraSampler = sampler
                    return if (path == "mixed-min") """
                    #extension GL_OES_EGL_image_external : require
                    precision mediump float;
                    varying vec2 $coord;
                    uniform samplerExternalOES $sampler;
                    uniform sampler2D uMask;
                    uniform vec4 uSkinLevels;
                    uniform float uMaskEnabled;
                    void main() {
                        vec3 c = texture2D($sampler, $coord).rgb;
                        gl_FragColor = vec4(c + 0.08 * uSkinLevels.y * uMaskEnabled * texture2D(uMask, $coord).r, 1.0);
                    }
                """.trimIndent() else VideoBeauty.fragmentShader(
                    0, sampler, coord, SIDE, SIDE, reshape = true, adjustableSkin = true, mtMask = full)
                }
            })
            try {
                val mask = if (full) MtSkinMask(checkNotNull(cameraSampler)) else null
                try {
                    ImageReader.newInstance(SIDE, SIDE, PixelFormat.RGBA_8888, 2).use { reader ->
                        val pending = LinkedBlockingQueue<Unit>()
                        reader.setOnImageAvailableListener({ pending.offer(Unit) }, Handler(Looper.getMainLooper()))
                        renderer.registerOutputSurface(reader.surface)
                        try {
                            TestInput(renderer.textureName).use { input ->
                                input.post { canvas ->
                                    canvas.drawColor(Color.rgb(83, 96, 108))
                                    canvas.drawRect(48f, 48f, 176f, 176f, Paint().apply { color = Color.rgb(sourceRed, 164, 139) })
                                }
                                val uv = input.textureMatrix()
                                val warp = if (path == "stock") null else FaceWarp()
                                warp?.apply(null, BeautySettings(), 0f)
                                var rgb = emptyList<List<Int>>()
                                fun window(): List<Int> {
                                    renderer.render(System.nanoTime(), uv, reader.surface)
                                    checkNotNull(pending.poll(3, TimeUnit.SECONDS)) { "$path: missing EGL window buffer" }
                                    return checkNotNull(reader.acquireNextImage()).use { image ->
                                        val plane = image.planes[0]
                                        rgb = listOf(112, 12).map { x -> (0..2).map { c ->
                                            plane.buffer.get(112 * plane.rowStride + x * plane.pixelStride + c).toInt() and 255
                                        } }
                                        rgb.map { it.first() }
                                    }
                                }
                                // Once per latched frame, as in NORMAL. No repair after snapshot.
                                val before = samplerState()
                                mask?.bindNormalFrame(renderer.textureName)
                                val first = window()
                                val firstRgb = rgb
                                val afterFirst = samplerState()
                                // White mask stays enabled across the raw tracking snapshot. Do not
                                // rebind it afterwards: a unit-1 mask would have been replaced/deleted.
                                val white = if (full) Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) } else null
                                try { mask?.apply(white, uv, enable = true) } finally { white?.recycle() }
                                warp?.rawFrame(true)
                                val snap = renderer.snapshot(size, uv)
                                val raw = try { listOf(112, 12).map { Color.red(snap.getPixel(it, 112)) } } finally { snap.recycle() }
                                warp?.rawFrame(false)
                                val postSnapshot = samplerState()
                                val next = window()
                                warp?.apply(null, BeautySettings(brighten = 100), 0f)
                                val bright = if (full) window() else null
                                // Same generated pattern, replay 5c's packed (mask,Y,warmth) contract.
                                // A fresh zero mask suppresses lift; stale evidence falls back to current color.
                                val guardPair = if (path == "normal") {
                                    val program = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, it, 0) }[0]
                                    val guard = GLES20.glGetUniformLocation(program, "uMaskMotionGuard")
                                    check(guard >= 0) { "5c debug shader missing guard" }
                                    listOf(Color.rgb(0, 172, 159), Color.BLACK).map { packed ->
                                        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                                        try { bitmap.eraseColor(packed); mask!!.apply(bitmap, uv, true) } finally { bitmap.recycle() }
                                        GLES20.glUniform1f(guard, 1f)
                                        window().first()
                                    }
                                } else null
                                val glError = GLES20.glGetError()
                                val msg = "$path gl=0x${glError.toString(16)} first=$first rawFbo=$raw after=$next whiteMask=$bright firstRGB=$firstRgb camera=${renderer.textureName} before=[$before] afterFirst=[$afterFirst] postSnapshot=[$postSnapshot] guarded=$guardPair renderer=${GLES20.glGetString(GLES20.GL_RENDERER)}"
                                instrumentation.sendStatus(0, android.os.Bundle().apply { putString("normalOes", msg) })
                                val valid = listOf(first, raw, next).all { kotlin.math.abs(it[0] - sourceRed) <= 3 && kotlin.math.abs(it[1] - 83) <= 3 }
                                if (guardPair != null && (kotlin.math.abs(guardPair[0] - sourceRed) > 3 || guardPair[1] <= guardPair[0] + 5)) failures.add("guard: $msg")
                                if (glError != GLES20.GL_NO_ERROR || !valid || (bright != null && bright[0] <= first[0] + 5)) failures.add(msg)
                            }
                        } finally { renderer.unregisterOutputSurface(reader.surface) }
                    }
                } finally { mask?.release() }
            } finally { renderer.release() }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** One producer post only. Compare window roles before changing any CameraX vertex/FBO state. */
    @Test fun mixedSamplerRolesOnOneFrame() {
        val renderer = OpenGlRenderer()
        var cameraName = ""
        renderer.init(DynamicRange.SDR, object : ShaderProvider {
            override fun createFragmentShader(sampler: String, coord: String): String {
                cameraName = sampler
                return SamplerRoleProbe.fragment(sampler, coord, "base")
            }
        })
        val failures = mutableListOf<String>()
        fun report(path: String, role: Int, red: List<Int>, glError: Int) {
            val expected = if (role == 0) listOf(202, 83) else List(2) { SamplerRoleProbe.sentinel }
            val row = "$path role=$role red=$red expected=$expected gl=0x${glError.toString(16)}"
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("roleProbe", row) })
            if (glError != GLES20.GL_NO_ERROR || !red.zip(expected).all { (a,b) -> kotlin.math.abs(a-b) <= 3 }) failures.add(row)
        }
        try {
            TestInput(renderer.textureName).use { input ->
                input.post { c -> c.drawColor(Color.rgb(83,96,108)); c.drawRect(48f,48f,176f,176f,Paint().apply { color = Color.rgb(202,164,139) }) }
                val mask = SamplerRoleProbe.texture()
                try {
                    val uv = input.textureMatrix()
                    ImageReader.newInstance(SIDE, SIDE, PixelFormat.RGBA_8888, 2).use { reader ->
                        val pending = LinkedBlockingQueue<Unit>()
                        reader.setOnImageAvailableListener({ pending.offer(Unit) }, Handler(Looper.getMainLooper()))
                        renderer.registerOutputSurface(reader.surface)
                        try {
                            val p = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM,it,0) }[0]
                            val s = GLES20.glGetUniformLocation(p,cameraName); val m = GLES20.glGetUniformLocation(p,"uMask")
                            val r = GLES20.glGetUniformLocation(p,"role"); check(minOf(s,m,r) >= 0)
                            GLES20.glUniform1i(m,2)
                            for (explicit in listOf(false,true)) for (role in 0..1) {
                                if (explicit) {
                                    GLES20.glUseProgram(p); GLES20.glUniform1i(s,0); GLES20.glUniform1i(m,2)
                                    GLES20.glActiveTexture(GLES20.GL_TEXTURE2); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,mask)
                                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,renderer.textureName)
                                }
                                GLES20.glUniform1i(r,role); renderer.render(System.nanoTime(),uv,reader.surface)
                                checkNotNull(pending.poll(3,TimeUnit.SECONDS)); val red = checkNotNull(reader.acquireNextImage()).use { image ->
                                    val plane = image.planes[0]; listOf(112,12).map { plane.buffer[112*plane.rowStride+it*plane.pixelStride].toInt() and 255 }
                                }
                                report("CameraX explicit=$explicit ${samplerState()}",role,red,GLES20.glGetError())
                            }
                            SamplerRoleProbe.direct(renderer.textureName,mask,::report)
                        } finally { renderer.unregisterOutputSurface(reader.surface) }
                    }
                } finally { GLES20.glDeleteTextures(1,intArrayOf(mask),0) }
            }
        } finally { renderer.release() }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** Independent first draws: same bitmap, fresh renderer/program, input queue and window per cell. */
    @Test fun firstDrawBindingFactors() {
        val chart = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).apply {
            density = Bitmap.DENSITY_NONE
            Canvas(this).apply {
                drawColor(Color.rgb(83, 96, 108))
                drawRect(48f, 48f, 176f, 176f, Paint().apply { color = Color.rgb(202, 164, 139) })
            }
        }
        val failures = mutableListOf<String>()
        try {
            // bit 0 = program, bit 1 = sampler writes, bit 2 = texture binds.
            for (bits in listOf(0, 7, 1, 2, 4, 3, 5, 6)) for (role in 0..1) {
                val renderer = OpenGlRenderer()
                var cameraName = ""
                renderer.init(DynamicRange.SDR, object : ShaderProvider {
                    override fun createFragmentShader(sampler: String, coord: String): String {
                        cameraName = sampler
                        return SamplerRoleProbe.fragment(sampler, coord, "base")
                    }
                })
                try {
                    TestInput(renderer.textureName).use { input ->
                        input.post { it.drawBitmap(chart, 0f, 0f, null) }
                        val uv = input.textureMatrix()
                        val mask = SamplerRoleProbe.texture()
                        try {
                            ImageReader.newInstance(SIDE, SIDE, PixelFormat.RGBA_8888, 2).use { reader ->
                                val pending = LinkedBlockingQueue<Unit>()
                                reader.setOnImageAvailableListener({ pending.offer(Unit) }, Handler(Looper.getMainLooper()))
                                renderer.registerOutputSurface(reader.surface)
                                try {
                                    val p = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, it, 0) }[0]
                                    val s = GLES20.glGetUniformLocation(p, cameraName)
                                    val m = GLES20.glGetUniformLocation(p, "uMask")
                                    val r = GLES20.glGetUniformLocation(p, "role")
                                    check(minOf(s, m, r) >= 0)
                                    GLES20.glUniform1i(m, 2) // Common baseline, including default.
                                    if (bits and 1 != 0) GLES20.glUseProgram(p)
                                    if (bits and 2 != 0) { GLES20.glUniform1i(s, 0); GLES20.glUniform1i(m, 2) }
                                    if (bits and 4 != 0) {
                                        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
                                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mask)
                                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                                        GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, renderer.textureName)
                                    }
                                    GLES20.glUniform1i(r, role) // Same point in every cell; never update between draws.
                                    val expected = if (role == 0) listOf(202, 83) else List(2) { SamplerRoleProbe.sentinel }
                                    for (draw in 1..2) {
                                        renderer.render(System.nanoTime(), uv, reader.surface)
                                        val error = GLES20.glGetError()
                                        checkNotNull(pending.poll(3, TimeUnit.SECONDS)) { "No window bits=$bits role=$role draw=$draw" }
                                        val red = checkNotNull(reader.acquireNextImage()).use { image ->
                                            val plane = image.planes[0]
                                            listOf(112, 12).map { x -> plane.buffer[112*plane.rowStride + x*plane.pixelStride].toInt() and 255 }
                                        }
                                        val row = "bits=$bits role=$role draw=$draw red=$red expected=$expected gl=0x${error.toString(16)}"
                                        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("firstDraw", row) })
                                        if (error != 0 || red.indices.any { kotlin.math.abs(red[it]-expected[it]) > 3 }) failures.add(row)
                                    }
                                } finally { renderer.unregisterOutputSurface(reader.surface) }
                            }
                        } finally { GLES20.glDeleteTextures(1, intArrayOf(mask), 0) }
                    }
                } finally { renderer.release() }
            }
        } finally { chart.recycle() }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun withTexture(adjustableSkin: Boolean = false, test: (OpenGlRenderer, FaceWarp, TestInput) -> Unit) {
        val renderer = OpenGlRenderer()
        renderer.init(DynamicRange.SDR, object : ShaderProvider {
            override fun createFragmentShader(sampler: String, coord: String) =
                VideoBeauty.fragmentShader(0, sampler, coord, SIDE, SIDE, reshape = true, adjustableSkin = adjustableSkin)
        })
        try {
            TestInput(renderer.textureName).use { test(renderer, FaceWarp(), it) }
        } finally {
            renderer.release()
        }
    }

    private class TestInput(name: Int) : AutoCloseable {
        private val texture = SurfaceTexture(name)
        private val surface = Surface(texture)
        private val frames = LinkedBlockingQueue<Unit>()
        init {
            texture.setDefaultBufferSize(SIDE, SIDE)
            texture.setOnFrameAvailableListener({ frames.offer(Unit) }, Handler(Looper.getMainLooper()))
        }

        fun post(draw: (Canvas) -> Unit) {
            val canvas = surface.lockCanvas(null)
            try {
                draw(canvas)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
            assertNotNull("No input texture frame", frames.poll(2, TimeUnit.SECONDS))
            texture.updateTexImage()
        }

        fun textureMatrix() = FloatArray(16).also(texture::getTransformMatrix)

        fun upright(rotation: Int): FloatArray {
            val source = textureMatrix()
            return FloatArray(16).also { Matrix.multiplyMM(it, 0, source, 0, bitmapToBufferMatrix(rotation), 0) }
        }

        override fun close() {
            surface.release()
            texture.release()
        }
    }

    private companion object {
        const val SIDE = 224
        val size = Size(SIDE, SIDE)
        val face = FaceGeometry(
            FacePoint(1f, 0f), FacePoint(0f, 1f), FacePoint(0.25f, 0.56f), FacePoint(0.75f, 0.56f),
            FacePoint(0.39f, 0.41f), FacePoint(0.61f, 0.41f), FacePoint(0.10f, 0.10f),
            FacePoint(0.50f, 0.22f), 0.56f, 0.64f, 0.17f,
            FacePoint(0.31f, 0.70f), FacePoint(0.69f, 0.70f), FacePoint(0.07f, 0.07f), FacePoint(1f, 1f)
        )
    }
}
