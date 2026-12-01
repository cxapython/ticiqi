// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.annotation.SuppressLint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat

/** Track screen-space motion so translating or resizing the handle under the finger doesn't affect the delta. */
@SuppressLint("ClickableViewAccessibility") // A tap does nothing; reset is exposed as an accessibility action.
internal fun View.installFloatingDrag(
    resetLabel: String? = null,
    reset: (() -> Boolean)? = null,
    start: () -> ((FloatPoint, Boolean) -> Unit)?
) {
    var gesture: ((FloatPoint, Boolean) -> Unit)? = null
    var origin = FloatPoint(0f, 0f)
    var lastDelta: FloatPoint? = null
    val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            gesture = start()
            origin = FloatPoint(e.x, e.y)
            lastDelta = null
            return gesture != null
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val move = gesture ?: return false
            val delta = FloatPoint(e2.x - origin.x, e2.y - origin.y)
            lastDelta = delta
            move(delta, false)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (gesture != null && reset?.invoke() == true) gesture = null
        }
    })
    detector.setIsLongpressEnabled(reset != null)
    if (resetLabel != null && reset != null) {
        ViewCompat.addAccessibilityAction(this, resetLabel) { _, _ -> reset() }
    }
    setOnTouchListener { _, event ->
        val screenEvent = MotionEvent.obtain(event)
        screenEvent.setLocation(event.rawX, event.rawY)
        try {
            detector.onTouchEvent(screenEvent)
        } finally {
            screenEvent.recycle()
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            gesture != null
        } else {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val delta = lastDelta
                    if (delta != null) gesture?.invoke(delta, true)
                    gesture = null
                    lastDelta = null
                }
            }
            true
        }
    }
}
