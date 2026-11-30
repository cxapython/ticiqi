// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import kotlin.math.pow

/** Time-based speed in dp/s; retain subpixel movement without restarting on slider changes. */
internal class ScrollRate(private val density: Float) {
    private var remainder = 0.0

    fun pixelsForFrame(speed: Int, elapsedMs: Long): Int {
        // Discard large timing gaps so a busy UI does not cause a visible jump.
        val elapsed = elapsedMs.coerceIn(0, 64)
        val fraction = speed.coerceIn(1, 100) / 100.0
        val distance = remainder + fraction.pow(1.5) * 100 * density * elapsed / 1_000
        return distance.toInt().also { remainder = distance - it }
    }

    fun reset() {
        remainder = 0.0
    }
}
