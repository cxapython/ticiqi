// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.SharedPreferences
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.wltechblog.teleprompter.databinding.ActivityMainBinding
import kotlin.math.roundToInt

internal class FloatingPrompt(
    private val binding: ActivityMainBinding,
    private val prefs: SharedPreferences
) {
    private data class Shape(val width: Float, val height: Float, val anchor: FloatPoint)
    private data class Window(val size: FloatPoint, val position: FloatPoint)

    private var shape = Shape(
        prefs.getFloat("prompt_width", 1f), prefs.getFloat("prompt_height", 1f),
        FloatPoint(prefs.getFloat("prompt_x", 0f), prefs.getFloat("prompt_y", 0f))
    )
    private var enabled = false

    init {
        val label = binding.root.context.getString(R.string.reset_prompt_window)
        binding.promptDragHandle.installFloatingDrag(label, ::reset) { startDrag(resize = false) }
        binding.promptResizeHandle.installFloatingDrag { startDrag(resize = true) }
    }

    fun layout(expanded: Boolean) = with(binding) {
        if (enabled != expanded) {
            enabled = expanded
            promptStage.expanded = expanded
            promptResizeHandle.isVisible = expanded
            promptDragHandle.setCompoundDrawablesRelativeWithIntrinsicBounds(
                R.drawable.ic_prompt_dash, 0, if (expanded) R.drawable.ic_floating_move else 0, 0
            )
            promptDragHandle.contentDescription = if (expanded) root.context.getString(R.string.move_prompt_window) else null
            promptScroll.layoutParams = (promptScroll.layoutParams as LinearLayout.LayoutParams).apply {
                height = if (expanded) 0 else -2
                weight = if (expanded) 1f else 0f
            }
            if (!expanded) {
                setCardSize(-1, -2)
                promptCard.translationX = 0f
                promptCard.translationY = 0f
            }
        }
        if (!expanded) return@with
        val area = area() ?: return@with
        val window = window(area)
        val width = window.size.x.roundToInt()
        setCardSize(width, window.size.y.roundToInt())
        val baseX = if (promptStage.layoutDirection == View.LAYOUT_DIRECTION_RTL) area.x - width else 0f
        promptCard.translationX = window.position.x - baseX
        promptCard.translationY = window.position.y
    }

    private fun setCardSize(width: Int, height: Int) {
        val params = binding.promptCard.layoutParams as FrameLayout.LayoutParams
        if (params.width == width && params.height == height) return
        params.width = width
        params.height = height
        binding.promptCard.layoutParams = params
    }

    private fun area(): FloatPoint? = binding.promptStage.run {
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        if (w > 0 && h > 0) FloatPoint(w.toFloat(), h.toFloat()) else null
    }

    private fun sizeLimits(area: FloatPoint) = FloatPoint(minOf(dp(148), area.x), minOf(dp(112), area.y))

    private fun movement(area: FloatPoint, size: FloatPoint) =
        DragRegion(0f, 0f, (area.x - size.x).coerceAtLeast(0f), (area.y - size.y).coerceAtLeast(0f))

    private fun window(area: FloatPoint): Window {
        val min = sizeLimits(area)
        val size = FloatPoint(
            (area.x * shape.width).coerceIn(min.x, area.x).roundToInt().toFloat().coerceAtMost(area.x),
            (area.y * shape.height).coerceIn(min.y, area.y).roundToInt().toFloat().coerceAtMost(area.y)
        )
        return Window(size, movement(area, size).fromFraction(shape.anchor))
    }

    private fun startDrag(resize: Boolean): ((FloatPoint, Boolean) -> Unit)? {
        if (!enabled) return null
        val area = area() ?: return null
        val start = window(area)
        val rtl = binding.promptStage.layoutDirection == View.LAYOUT_DIRECTION_RTL
        return { delta, finished ->
            val current = area()
            if (enabled && current != null) {
                val min = sizeLimits(current)
                val size: FloatPoint
                val origin: FloatPoint
                if (resize) {
                    val right = (start.position.x + start.size.x).coerceIn(min.x, current.x)
                    val left = start.position.x.coerceIn(0f, current.x - min.x)
                    val top = start.position.y.coerceIn(0f, current.y - min.y)
                    size = FloatPoint(
                        (start.size.x + if (rtl) -delta.x else delta.x)
                            .coerceIn(min.x, if (rtl) right else current.x - left),
                        (start.size.y + delta.y).coerceIn(min.y, current.y - top)
                    )
                    origin = FloatPoint(if (rtl) right - size.x else left, top)
                } else {
                    size = window(current).size
                    origin = start.position + delta
                }
                shape = Shape(size.x / current.x, size.y / current.y, movement(current, size).toFraction(origin))
                layout(true)
                if (finished) save()
            }
        }
    }

    private fun reset(): Boolean {
        if (!enabled) return false
        shape = Shape(1f, 1f, FloatPoint(0f, 0f))
        layout(true)
        save()
        return true
    }

    private fun save() = prefs.edit().putFloat("prompt_width", shape.width).putFloat("prompt_height", shape.height)
        .putFloat("prompt_x", shape.anchor.x).putFloat("prompt_y", shape.anchor.y).apply()

    private fun dp(value: Int) = value * binding.root.resources.displayMetrics.density
}
