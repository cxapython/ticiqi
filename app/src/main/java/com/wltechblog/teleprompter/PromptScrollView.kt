// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ScrollView

class PromptScrollView(context: Context, attrs: AttributeSet) : ScrollView(context, attrs) {
    var onDragInteraction: ((Boolean) -> Unit)? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            onDragInteraction?.invoke(true)
            return super.dispatchTouchEvent(event).also {
                if (!it) onDragInteraction?.invoke(false)
            }
        }
        return super.dispatchTouchEvent(event).also {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                onDragInteraction?.invoke(false)
            }
        }
    }

    // Manual positioning should stay where the finger leaves it, even during auto-scroll.
    override fun fling(velocityY: Int) = Unit
}
