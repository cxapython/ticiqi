package com.wltechblog.teleprompter.mtlab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.impl.CameraInternal
import androidx.core.util.Consumer
import com.wltechblog.teleprompter.BeautyCameraRoute
import com.wltechblog.teleprompter.CheekRegion
import com.wltechblog.teleprompter.FaceGeometry
import com.wltechblog.teleprompter.BeautySettings
import com.wltechblog.teleprompter.VideoBeautyProcessor
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Feeds the actual processor when requested; DIRECT is a Surface baseline, not a HAL/CameraX session. */
@SuppressLint("RestrictedApi")
internal fun withSyntheticBeautySurface(
    context: Context, size: Size, route: BeautyCameraRoute, settings: BeautySettings,
    outputSize: Size = size,
    read: (Image) -> Unit = {}, onProcessor: (VideoBeautyProcessor) -> Unit = {},
    locateCheeks: (FaceGeometry?) -> CheekRegion? = CheekRegion.Companion::from,
    run: (post: ((Canvas) -> Unit) -> Unit) -> Unit
) {
    val error = AtomicReference<Throwable?>()
    val drain = HandlerThread("SyntheticBeautySurface-drain").apply { start() }
    val reader = ImageReader.newInstance(outputSize.width, outputSize.height, PixelFormat.RGBA_8888, 3)
    reader.setOnImageAvailableListener({ target ->
        try {
            target.acquireNextImage()?.use(read)
        } catch (failure: Exception) {
            error.compareAndSet(null, failure)
        }
    }, Handler(drain.looper))
    var processor: VideoBeautyProcessor? = null
    var request: SurfaceRequest? = null
    val closed = CountDownLatch(1)
    try {
        val input = if (route == BeautyCameraRoute.DIRECT) reader.surface else {
            val m3 = route == BeautyCameraRoute.M3
            val effect = VideoBeautyProcessor(context, settings, {}, { _, e -> error.set(e) },
                { _, e -> error.set(e) }, onMtError = { _, e -> error.set(e) },
                mtEnabled = m3, mtRtPassthrough = m3, locateCheeks = locateCheeks)
            processor = effect
            onProcessor(effect)
            val camera = Proxy.newProxyInstance(CameraInternal::class.java.classLoader,
                arrayOf(CameraInternal::class.java)) { _, method, _ ->
                error("Unexpected real-camera call: ${method.name}")
            } as CameraInternal
            val source = SurfaceRequest(size, camera) {}
            request = source
            source.updateTransformationInfo(SurfaceRequest.TransformationInfo.of(
                Rect(0, 0, size.width, size.height), 0, Surface.ROTATION_0, false, Matrix(), false))
            effect.onOutputSurface(object : SurfaceOutput {
                override fun getSurface(executor: Executor, listener: Consumer<SurfaceOutput.Event>) = reader.surface
                override fun getTargets() = CameraEffect.PREVIEW
                override fun getSize() = outputSize
                override fun close() = closed.countDown()
                override fun updateTransformMatrix(updated: FloatArray, original: FloatArray) {
                    original.copyInto(updated)
                }
            })
            effect.onInputSurface(source)
            source.deferrableSurface.surface.get(8, TimeUnit.SECONDS)
        }
        run { draw ->
            error.get()?.let { throw AssertionError("Synthetic beauty surface failed", it) }
            val canvas = input.lockCanvas(null)
            try {
                draw(canvas)
            } finally {
                input.unlockCanvasAndPost(canvas)
            }
        }
        error.get()?.let { throw AssertionError("Synthetic beauty surface failed", it) }
    } finally {
        request?.deferrableSurface?.close()
        processor?.close()
        val released = processor == null || closed.await(5, TimeUnit.SECONDS)
        reader.setOnImageAvailableListener(null, null)
        drain.quitSafely()
        drain.join(2_000)
        reader.close()
        check(released) { "Synthetic output did not release" }
    }
}
