package com.wltechblog.teleprompter

import android.app.AlertDialog
import android.content.Context
import android.util.Size
import androidx.camera.core.processing.OpenGlRenderer
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import android.view.View
import android.widget.Toast
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Debug only. One confirmation, one preview, one private atomic replacement; never record audio/video. */
internal object PreviewPair {
    const val ENABLED = true
    private class Request(owner: VideoBeautyProcessor) {
        val processor = WeakReference(owner)
        val expires = SystemClock.uptimeMillis() + 3000
    }
    private val pending = AtomicReference<Request?>()
    private val writer by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    fun arm(owner: VideoBeautyProcessor) { pending.set(Request(owner)) }
    fun disarmSingle() { pending.set(null) }
    fun cancel() { disarmSingle(); LiveAb.cancel() }
    fun take(owner: VideoBeautyProcessor): Boolean {
        val req = pending.get() ?: return false
        return req.processor.get() === owner && pending.compareAndSet(req,null) && SystemClock.uptimeMillis() < req.expires
    }
    fun install(button: View, current: () -> VideoBeautyProcessor?) {
        button.setOnLongClickListener {
            val owner = current()
            if (owner == null) notify(button.context,"请先打开 M3 美颜预览，并停止录像。")
            else LiveAb.menu(button.context,owner,current) { AlertDialog.Builder(button.context).setTitle("保存一对同帧诊断图？")
                .setMessage("仅取下一帧的原始输入与美颜预览，不录音、不录像。结果只在本机缓存，覆盖上一对。")
                .setNegativeButton("取消",null).setPositiveButton("保存一对") { _, _ ->
                    if (current() === owner) arm(owner)
                }.show() }
            true
        }
    }
    private fun notify(ctx: Context, text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx.applicationContext,text,Toast.LENGTH_SHORT).show() }
    }
    @android.annotation.SuppressLint("RestrictedApi")
    fun capture(ctx: Context, renderer: OpenGlRenderer, effect: FaceWarp, size: Size, uv: FloatArray, metadata: String) {
        // M3 output is on unit 2; CameraX snapshot uses unit 1 as scratch.
        // Both readbacks precede the next updateTexImage; no second RT/LUT or detector pass.
        var input: Bitmap? = null
        var output: Bitmap? = null
        try {
            effect.rawFrame(true)
            input = renderer.snapshot(size, uv)
            effect.rawFrame(false)
            output = renderer.snapshot(size, uv)
            save(ctx,input,output,metadata)
            input = null; output = null // Writer owns the bitmaps now.
        } catch (e: RuntimeException) {
            notify(ctx,"读取诊断帧失败，未保存。")
        } finally {
            effect.rawFrame(false)
            android.opengl.GLES20.glBindFramebuffer(android.opengl.GLES20.GL_FRAMEBUFFER, 0)
            input?.recycle(); output?.recycle()
        }
    }
    private fun save(ctx: Context, input: Bitmap, output: Bitmap, metadata: String) {
        writer.execute {
            try {
                val file = AtomicFile(File(ctx.cacheDir,"preview-frame-pair.zip")); val stream = file.startWrite()
                try {
                    // AtomicFile must still own an open stream at finishWrite.
                    val sink = object : java.io.FilterOutputStream(stream) {
                        override fun write(b: ByteArray, off: Int, len: Int) = stream.write(b,off,len)
                        override fun close() = flush()
                    }
                    ZipOutputStream(sink.buffered()).use { zip ->
                        zip.setLevel(0) // PNG payloads are already compressed.
                        for ((name,img) in listOf("input.png" to input,"output.png" to output)) {
                            zip.putNextEntry(ZipEntry(name)); check(img.compress(Bitmap.CompressFormat.PNG,100,zip)); zip.closeEntry()
                        }
                        zip.putNextEntry(ZipEntry("frame.txt")); zip.write(metadata.toByteArray()); zip.closeEntry()
                    }
                    file.finishWrite(stream)
                } catch (t: Throwable) { file.failWrite(stream); throw t }
                notify(ctx,"同帧对照已保存到本机应用缓存。")
            } catch (e: Exception) { notify(ctx,"诊断对照未保存。") }
            finally { input.recycle(); output.recycle() }
        }
    }
}
