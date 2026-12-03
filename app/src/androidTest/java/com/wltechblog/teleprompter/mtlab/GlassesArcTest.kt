package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.opengl.EGL14
import android.opengl.GLES20.*
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.BeautySettings
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.*

/** Only packaged in the instrumentation APK. No camera, recorder, network or media files. */
class GlassesArcTest {
    private val size = 224
    private fun curve(x: Int) = 102 - ((x - 134) * (x - 134) / 95.0).roundToInt()
    private fun fixture(base: Bitmap, glint: Boolean, sourceArc: Boolean): Bitmap =
        base.copy(Bitmap.Config.ARGB_8888, true).apply {
            for (y in 66..150) for (x in 88..181) {
                val d = y - curve(x)
                setPixel(x, y, when {
                    abs(x - 134) <= 23 && glint && d in -2..-1 -> Color.rgb(238,235,229)
                    abs(x - 134) <= 23 && d in -2..2 -> Color.rgb(39,34,33)
                    abs(x - 134) <= 23 && sourceArc && d in 9..10 -> Color.rgb(208,169,147)
                    else -> Color.rgb(198,159,137)
                })
            }
        }
    private fun mask(shift: Int?) = Bitmap.createBitmap(size,size, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
        if (shift != null) for (x in 111..157) for (d in -2..2) setPixel(x,curve(x)+shift+d,Color.BLACK)
    }

    private fun read(fbo: Int): ByteArray {
        val old = IntArray(1); glGetIntegerv(GL_FRAMEBUFFER_BINDING, old, 0)
        val buf = ByteBuffer.allocateDirect(size * size * 4)
        try {
            glBindFramebuffer(GL_FRAMEBUFFER, fbo)
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
            glReadPixels(0,0,size,size,GL_RGBA,GL_UNSIGNED_BYTE,buf)
            check(glGetError() == GL_NO_ERROR)
            return ByteArray(buf.capacity()).also { buf.get(it) }
        } finally { glBindFramebuffer(GL_FRAMEBUFFER, old[0]) }
    }

    // Positive d is below the lower rim, in bitmap coordinates. One sample per column.
    private fun profile(bytes: ByteArray, d: Int) = (127..141).map { x ->
        val i = 4 * ((curve(x)+d) * size + x)
        fun c(k: Int) = bytes[i+k].toInt() and 255
        .299*c(0) + .587*c(1) + .114*c(2)
    }.average()
    private fun StringBuilder.line(vararg values: Any) = appendLine(values.joinToString(",") {
        if (it is Double) String.format(Locale.ROOT,"%.4f",it) else it.toString()
    })

    @Test fun sameInputStageProfiles() {
        val inst = InstrumentationRegistry.getInstrumentation(); val ctx = inst.targetContext
        val face = inst.context.assets.open("reshape_portrait.jpg").use(BitmapFactory::decodeStream)
        require(face.width == size && face.height == size)
        val identity = FloatArray(16).apply { Matrix.setIdentityM(this,0) }
        // Landmarks of the fixture portrait are held fixed, not claimed detections of the drawn rim.
        val detector = MtRealtimeEngine(ctx) { android.util.Log.e("GlassesArc", "fixture detector", it) }
        val detected = try {
            detector.submit(face.copy(Bitmap.Config.ARGB_8888,false), identity,SystemClock.uptimeMillis(),1)
            val start = SystemClock.uptimeMillis()
            while (detector.latest == null && SystemClock.uptimeMillis()-start < 10000) Thread.sleep(20)
            requireNotNull(detector.claimLatest())
        } finally { detector.close() }
        val f = detected.faces.first()
        val packet = MtRtPassthrough.FacePacket(1,size,size,arrayOf(f.bounds),arrayOf(f.points),
            floatArrayOf(f.yaw),floatArrayOf(f.pitch),floatArrayOf(f.roll),intArrayOf(f.id))
        val thread = Thread.currentThread(); val name = thread.name; thread.name = "GLThread-glasses"
        val (display,context,surface) = createEgl(size,size)
        val pass = MtRtPassthrough(); MtRtPassthrough.reset()
        val dir = java.io.File(ctx.cacheDir,"arc-fixture").apply { mkdirs() }
        val csv = StringBuilder("rim,mask,settings,stage,d,luma\n")
        try {
            pass.init(ctx,size,size); pass.updateFaces(packet)
            check(MtRtPassthrough.beautyConfigLoaded && MtRtPassthrough.kernelConfigLoaded)
            val tex = IntArray(1); glGenTextures(1,tex,0)
            val input = IntArray(1); glGenFramebuffers(1,input,0)
            for (rim in listOf("dark","glint","sourceArc")) {
                val bmp = fixture(face,rim != "dark",rim == "sourceArc")
                glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D,tex[0]); GLUtils.texImage2D(GL_TEXTURE_2D,0,bmp,0)
                for (s in listOf(GL_TEXTURE_MIN_FILTER,GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D,s,GL_LINEAR)
                for (s in listOf(GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D,s,GL_CLAMP_TO_EDGE)
                glBindFramebuffer(GL_FRAMEBUFFER,input[0]); glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,tex[0],0)
                val raw = read(input[0]); bmp.recycle()
                for ((mn,shift) in listOf("flat" to null,"aligned" to 0,"lag+8" to 8,"lag+16" to 16)) {
                    val m = mask(shift); pass.updateSkinMask(m,identity)
                    for ((sn,settings) in listOf("zero" to BeautySettings(), "smooth" to BeautySettings(skin=60,brighten=0),
                        "bright" to BeautySettings(brighten=50), "both" to BeautySettings(skin=60,brighten=50))) {
                        pass.updateBeauty(settings)
                        val stages = linkedMapOf("raw" to raw)
                        pass.renderFrame2D(tex[0]) { key,fbo -> stages[key] = read(fbo) }
                        assertEquals(listOf("raw","skin","rt","lut"),stages.keys.toList())
                        if (sn == "zero") for (d in -5..30) assertEquals("neutral rim profile d=$d",
                            profile(raw,d),profile(stages.getValue("skin"),d),1.0)
                        fun band(stage: String, d: Int) = stages.getValue(stage).let { profile(it,d)-profile(it,28) }
                        if (rim == "glint" && mn == "flat" && sn == "smooth") {
                            assertEquals(0.0, band("raw",10), 0.01)
                            assertTrue("detached bright peak after smoothing", (5..15).maxOf { band("skin",it) } < 1.0)
                        }
                        if (rim == "glint" && shift != null && shift > 0 && sn == "bright") {
                            assertTrue("missed displaced mask", band("skin",shift) < -8.0)
                            assertEquals(0.0,band("skin",24),0.1)
                        }
                        if (rim == "sourceArc" && sn == "zero") {
                            assertTrue("lost input witness",band("raw",9) > 9 && band("lut",9) > 8)
                        }
                        for ((key,bytes) in stages) for (d in -5..30) csv.line(rim,mn,sn,key,d,profile(bytes,d))
                    }
                    pass.updateSkinMask(null); m.recycle()
                }
            }
            glDeleteTextures(1,tex,0); glDeleteFramebuffers(1,input,0)
            assertTrue(MtRtPassthrough.faceInjects == 1 && MtRtPassthrough.framesRendered == 48 &&
                MtRtPassthrough.kernelRenders == 48 && MtRtPassthrough.glErrors == 0 && MtRtPassthrough.kernelErrors == 0 && !MtRtPassthrough.degraded)
            java.io.File(dir,"profiles.csv").writeText(csv.toString())
        } finally {
            pass.release(); EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display,surface); EGL14.eglDestroyContext(display,context); EGL14.eglTerminate(display)
            thread.name = name; detected.mask?.recycle(); face.recycle()
        }
    }
}
