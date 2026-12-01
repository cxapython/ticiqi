// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** Cap the overlay on full-screen video; in reading mode let the script fill the stage. */
class PromptStage(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    var expanded: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun measureChildWithMargins(
        child: View, parentWidthMeasureSpec: Int, widthUsed: Int,
        parentHeightMeasureSpec: Int, heightUsed: Int
    ) {
        val spec = if (expanded || MeasureSpec.getMode(parentHeightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            parentHeightMeasureSpec
        } else {
            val available = MeasureSpec.getSize(parentHeightMeasureSpec)
            val limit = (216 * resources.displayMetrics.density).roundToInt()
            MeasureSpec.makeMeasureSpec(minOf((available * 0.64f).roundToInt(), limit), MeasureSpec.AT_MOST)
        }
        super.measureChildWithMargins(child, parentWidthMeasureSpec, widthUsed, spec, heightUsed)
    }
}
