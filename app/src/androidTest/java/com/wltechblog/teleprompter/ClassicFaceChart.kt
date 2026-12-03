// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import kotlin.math.abs

/** Deterministic synthetic skin texture, dark pupils and a neutral surround. No photo or model input. */
internal object ClassicFaceChart {
    const val SIZE = 224
    // Known locations in the synthetic chart, not measurements of detector accuracy.
    val cheeks = CheekRegion(FacePoint(0.38f, 0.5f), FacePoint(0.62f, 0.5f), 0.16f)
    val profiles get() = listOf(BeautySettings(), BeautySettings.Natural,
        BeautySettings.Classic.copy(classicWhitening = false), BeautySettings.Classic)

    fun pixels(): IntArray {
        val random = java.util.Random(641350L)
        fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
        return IntArray(SIZE * SIZE) { i ->
            val x = i % SIZE - 112; val y = i / SIZE - 112
            val n = random.nextInt(31) - 15
            when {
                x < -77 && y > 18 -> rgb(202, 164, 139) // skin-colored background, flat interior
                x*x / 4900.0 + y*y / 8100.0 > 1 -> rgb(83, 96, 108)
                (abs(x)-28)*(abs(x)-28) + (y+23)*(y+23) < 36 -> rgb(43, 39, 37)
                (abs(x)-28)*(abs(x)-28)/169.0 + (y+23)*(y+23)/64.0 < 1 -> rgb(234, 228, 221)
                x*x/324.0 + (y-40)*(y-40)/36.0 < 1 -> rgb(147, 78, 83)
                else -> rgb(202+n, 164+n, 139+n)
            }
        }
    }

    data class Sample(val cheek: Double, val variance: Double, val clipped: Double,
                      val background: List<Double>, val eyeContrast: Double, val warmth: Double, val skinBackdrop: List<Double>)

    fun sample(pixel: (Int, Int) -> Int): Sample {
        fun channels(c: Int) = listOf(c shr 16 and 255, c shr 8 and 255, c and 255)
        fun lum(c: List<Int>) = 0.2126*c[0] + 0.7152*c[1] + 0.0722*c[2]
        fun region(xs: IntRange, ys: IntRange) = ys.flatMap { y -> xs.map { x -> channels(pixel(x,y)) } }
        val cheek = region(74..99, 105..123)
        val values = cheek.map(::lum); val mean = values.average()
        val bg = region(8..25, 36..91)
        val pupil = region(83..85, 88..90).map(::lum).average()
        val sclera = region(92..94, 88..90).map(::lum).average()
        val backdrop = region(7..18, 155..171)
        return Sample(mean, values.map { (it-mean)*(it-mean) }.average(),
            cheek.count { it.max() >= 252 }.toDouble()/cheek.size,
            (0..2).map { c -> bg.map { it[c] }.average() }, sclera-pupil, cheek.map { (it[0]-it[2]).toDouble() }.average(),
            (0..2).map { c -> backdrop.map { it[c] }.average() })
    }

    fun verify(samples: List<Sample>) {
        val (off, natural, linear, classic) = samples
        val msg = "off/natural/old50/classic: $samples"
        check(off.cheek > 100 && off.eyeContrast > 65) { "Unlit or invalid OFF baseline: $off" }
        check(off.warmth - classic.warmth > 9) { "Equal-luma lift is not a color map: $msg" }
        check((0..2).all { abs(classic.skinBackdrop[it]-off.skinBackdrop[it]) < 2 }) { msg }
        check(classic.cheek > linear.cheek + 3 && classic.cheek > natural.cheek + 4) { msg }
        check(classic.clipped < 0.01 && classic.variance < off.variance * 0.85) { msg }
        check(classic.eyeContrast > 65 && classic.eyeContrast > off.eyeContrast * 0.65) { msg }
        check((0..2).all { abs(classic.background[it]-off.background[it]) < 2 }) { msg }
    }
}
