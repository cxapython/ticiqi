// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.camera.view.PreviewView

/** A non-interactive guide. CameraX never sees this view or its drawing. */
class BeautyFaceOutlineView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    internal var preview: PreviewView? = null
    private var contour: FloatArray? = null
    private var mapped = FloatArray(0)
    private val path = Path()
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    internal fun setContour(sensorPoints: FloatArray?) {
        if (contour == null && sensorPoints == null) return
        contour = sensorPoints
        invalidate()
    }

    @SuppressLint("RestrictedApi") // PreviewView sensor mapping in the pinned CameraX 1.3.4.
    override fun onDraw(canvas: Canvas) {
        val points = contour ?: return
        val camera = preview ?: return
        if (!camera.isShown || camera.width != width || camera.height != height) return
        val map = camera.sensorToViewTransform ?: return
        if (mapped.size != points.size) mapped = FloatArray(points.size)
        map.mapPoints(mapped, points)
        if (mapped.size < 6 || mapped.any { !it.isFinite() }) return
        path.rewind()
        path.moveTo(mapped[0], mapped[1])
        for (i in 2 until mapped.size step 2) path.lineTo(mapped[i], mapped[i + 1])
        path.close()
        paint.color = Color.argb(190, 8, 30, 36)
        paint.strokeWidth = 3.8f * density
        canvas.drawPath(path, paint)
        paint.color = Color.rgb(93, 248, 241)
        paint.strokeWidth = 1.8f * density
        canvas.drawPath(path, paint)
    }
}
