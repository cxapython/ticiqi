package com.wltechblog.teleprompter.mtlab

import android.graphics.Bitmap
import com.meitu.core.MTRtEffectRender

@Suppress("UNUSED_PARAMETER")
internal class NativeMaskPass(engine:MTRtEffectRender,w:Int,h:Int) {
    fun frame(on:Boolean,twoD:Boolean,input:Int,bitmap:Bitmap?,uv:FloatArray,makeTexture:()->Int,
              makeFbo:(Int)->Int,link:(String)->Int,quad:()->Unit) {}
    fun release() {}
}
