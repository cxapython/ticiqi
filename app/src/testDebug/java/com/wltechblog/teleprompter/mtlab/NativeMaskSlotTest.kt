package com.wltechblog.teleprompter.mtlab

import org.junit.Assert.*
import org.junit.Test

class NativeMaskSlotTest {
    @Test fun clearBeforeBuildingEveryFrameAndOnceOnExit() {
        val writes = mutableListOf<String>()
        val slot = NativeMaskSlot { id,w,h -> writes += "$id:$w:$h" }
        fun draw(on:Boolean, id:Int) = slot.frame(on, 320, 224) { writes += "draw"; id }
        draw(false, 18); draw(true, 18); draw(true, 0); draw(true, 18); draw(false, 18); draw(false, 18)
        assertEquals(listOf("0:0:0", "draw", "18:320:224", "0:0:0", "draw", "0:0:0", "draw", "18:320:224", "0:0:0"), writes)
    }
    @Test fun producerFailureLeavesOnlyTheClear() {
        val ids = mutableListOf<Int>(); val slot = NativeMaskSlot { id,_,_ -> ids += id }
        try { slot.frame(true, 320, 224) { error("incomplete FBO") }; fail() } catch (_:IllegalStateException) {}
        assertEquals(listOf(0), ids)
    }
}
