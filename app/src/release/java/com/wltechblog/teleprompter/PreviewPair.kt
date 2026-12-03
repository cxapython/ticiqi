package com.wltechblog.teleprompter

import android.content.Context
import android.util.Size
import androidx.camera.core.processing.OpenGlRenderer
import android.view.View

/** Compile-time disabled. No UI listener, request state, file IO or image writer in release. */
@Suppress("UNUSED_PARAMETER")
internal object PreviewPair {
    const val ENABLED = false
    fun install(button: View, current: () -> VideoBeautyProcessor?) = Unit
    fun take(owner: VideoBeautyProcessor) = false
    fun cancel() = Unit
    @android.annotation.SuppressLint("RestrictedApi")
    fun capture(ctx: Context, renderer: OpenGlRenderer, effect: FaceWarp, size: Size, uv: FloatArray, metadata: String) = Unit
}
