package com.wltechblog.teleprompter.mtlab

import com.meitu.core.MTRtEffectRender

/** A zero write is a *native flush*, not just resetting the cached Java struct. */
internal class NativeMaskSlot(private val write:(Int,Int,Int)->Unit) {
    private var active=false
    fun frame(selected:Boolean,width:Int,height:Int,produce:()->Int) {
        if (!selected && !active) return
        write(0,0,0)
        active=selected
        if (selected) {
            val texture=produce()
            if (texture>0) write(texture,width,height)
        }
    }
}
internal fun writeSkinSlot(engine:MTRtEffectRender, texture:Int, width:Int, height:Int) {
    engine.rtEffectMaskTexture.apply {
        skinMaskTexture=texture;skinMaskTextureWidth=width;skinMaskTextureHeight=height
    }
    engine.flushRtEffectMaskTexture()
}
