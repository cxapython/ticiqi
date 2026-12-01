// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import kotlin.math.roundToInt

internal data class FloatPoint(val x: Float, val y: Float) {
    operator fun plus(other: FloatPoint) = FloatPoint(x + other.x, y + other.y)
}

/** Bounds for the top-left corner of a floating view, not for its full rectangle. */
internal data class DragRegion(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun clamp(point: FloatPoint) = FloatPoint(point.x.coerceIn(left, right), point.y.coerceIn(top, bottom))

    fun fromFraction(point: FloatPoint) = FloatPoint(
        left + (right - left) * point.x.coerceIn(0f, 1f),
        top + (bottom - top) * point.y.coerceIn(0f, 1f)
    )

    fun toFraction(point: FloatPoint): FloatPoint {
        val p = clamp(point)
        return FloatPoint(
            if (right == left) 0f else (p.x - left) / (right - left),
            if (bottom == top) 0f else (p.y - top) / (bottom - top)
        )
    }
}

private const val PREVIEW_HEIGHT_PER_WIDTH = 1.25f

internal fun previewHeight(width: Int): Int = (width * PREVIEW_HEIGHT_PER_WIDTH).roundToInt()

internal fun previewWidthForHeight(height: Int): Int = (height.coerceAtLeast(0) / PREVIEW_HEIGHT_PER_WIDTH).toInt()

/** Project a top-left handle's drag onto the aspect-ratio diagonal. */
internal fun resizedPreviewWidth(startWidth: Float, delta: FloatPoint): Float = startWidth -
    (delta.x + PREVIEW_HEIGHT_PER_WIDTH * delta.y) / (1f + PREVIEW_HEIGHT_PER_WIDTH * PREVIEW_HEIGHT_PER_WIDTH)
