// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.camera.core.DynamicRange
import androidx.camera.core.processing.OpenGlRenderer
import androidx.camera.core.processing.ShaderProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@SuppressLint("RestrictedApi")
class VideoBeautyTest {
    @Test fun shaderPassesOffAndBrightensSkinMoreThanNeutralBackground() {
        val original = render(VideoBeauty.OFF)
        val bright = render(100)
        try {
            val skinBefore = Color.red(original.getPixel(156, 128))
            val grayBefore = Color.red(original.getPixel(228, 128))
            assertTrue("Original skin red $skinBefore", abs(skinBefore - 186) <= 2)
            assertTrue("Original gray red $grayBefore", abs(grayBefore - 135) <= 2)
            val skinLift = Color.red(bright.getPixel(156, 128)) - skinBefore
            val grayLift = Color.red(bright.getPixel(228, 128)) - grayBefore
            assertTrue("Skin lift $skinLift, background lift $grayLift", skinLift > grayLift + 5)
        } finally {
            original.recycle()
            bright.recycle()
        }
    }

    @Test fun softPresetReducesMinorSkinTexture() {
        val original = render(VideoBeauty.OFF)
        val soft = render(90)
        try {
            fun contrast(bitmap: Bitmap) = abs(Color.red(bitmap.getPixel(60, 128)) - Color.red(bitmap.getPixel(61, 128)))
            assertTrue("Original contrast ${contrast(original)}, soft ${contrast(soft)}", contrast(soft) < contrast(original) - 2)
        } finally {
            original.recycle()
            soft.recycle()
        }
    }

    private fun render(level: Int): Bitmap {
        val renderer = OpenGlRenderer()
        val size = Size(256, 256)
        renderer.init(DynamicRange.SDR, object : ShaderProvider {
            override fun createFragmentShader(sampler: String, coord: String) =
                VideoBeauty.fragmentShader(level, sampler, coord, size.width, size.height)
        })
        try {
            val frameReady = CountDownLatch(1)
            val texture = SurfaceTexture(renderer.textureName)
            val surface = Surface(texture)
            try {
                texture.setDefaultBufferSize(size.width, size.height)
                texture.setOnFrameAvailableListener({ frameReady.countDown() }, Handler(Looper.getMainLooper()))
                val canvas = surface.lockCanvas(null)
                try {
                    canvas.drawColor(Color.rgb(135, 135, 135))
                    val paint = Paint()
                    paint.color = Color.rgb(186, 139, 117)
                    canvas.drawRect(0f, 0f, 192f, 256f, paint)
                    paint.color = Color.rgb(200, 153, 131)
                    for (x in 1 until 96 step 2) canvas.drawRect(x.toFloat(), 0f, (x + 1).toFloat(), 256f, paint)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                assertTrue("No GPU input frame", frameReady.await(2, TimeUnit.SECONDS))
                texture.updateTexImage()
                val matrix = FloatArray(16)
                texture.getTransformMatrix(matrix)
                return renderer.snapshot(size, matrix)
            } finally {
                surface.release()
                texture.release()
            }
        } finally {
            renderer.release()
        }
    }
}
