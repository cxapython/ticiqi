// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** The card wraps short scripts; long ones get a viewport rather than taking over the preview. */
class PromptStage(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    override fun measureChildWithMargins(
        child: View, parentWidthMeasureSpec: Int, widthUsed: Int,
        parentHeightMeasureSpec: Int, heightUsed: Int
    ) {
        val spec = if (MeasureSpec.getMode(parentHeightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            parentHeightMeasureSpec
        } else {
            val available = MeasureSpec.getSize(parentHeightMeasureSpec)
            val limit = (216 * resources.displayMetrics.density).roundToInt()
            MeasureSpec.makeMeasureSpec(minOf((available * 0.64f).roundToInt(), limit), MeasureSpec.AT_MOST)
        }
        super.measureChildWithMargins(child, parentWidthMeasureSpec, widthUsed, spec, heightUsed)
    }
}
