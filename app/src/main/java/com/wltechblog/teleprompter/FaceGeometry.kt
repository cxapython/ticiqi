// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import kotlin.math.abs
import kotlin.math.hypot

internal data class BeautySettings(
    val skin: Int = 0,
    val slim: Int = 0,
    val eyes: Int = 0,
    val forehead: Int = 0,
    val brighten: Int = skin,
    val nose: Int = 0,
    val chin: Int = 0,
    val jaw: Int = 0,
    val ruddy: Int = 0,
    val temperature: Int = 0,
    val classicWhitening: Boolean = false
) {
    val reshapes get() = slim > 0 || eyes > 0 || forehead > 0 || nose > 0 || chin != 0 || jaw > 0
    val enabled get() = skin > 0 || brighten > 0 || ruddy > 0 || temperature != 0 || reshapes

    companion object {
        // Measured one-way controls. Unsupported/signed adjustments remain neutral.
        val Classic = BeautySettings(skin = 64, brighten = 50, slim = 50, eyes = 50, classicWhitening = true)

        val Natural = BeautySettings(skin = 26, brighten = 22, slim = 16, eyes = 13, nose = 10, jaw = 8)
    }
}

internal data class FacePoint(val x: Float, val y: Float) {
    operator fun plus(other: FacePoint) = FacePoint(x + other.x, y + other.y)
    operator fun minus(other: FacePoint) = FacePoint(x - other.x, y - other.y)
    operator fun times(t: Float) = FacePoint(x * t, y * t)
    fun dot(other: FacePoint) = x * other.x + y * other.y
    fun length() = hypot(x, y)
    fun mix(other: FacePoint, t: Float) = this + (other - this) * t
}

internal data class FaceDetails(
    val noseBase: FacePoint,
    val wings: FacePoint,
    val mouth: FacePoint,
    val chin: FacePoint
) {
    fun mix(other: FaceDetails, t: Float) = FaceDetails(noseBase.mix(other.noseBase, t),
        wings.mix(other.wings, t), mouth.mix(other.mouth, t), chin.mix(other.chin, t))
}

/** Sites and axes in aspect-corrected camera texture coordinates, not PreviewView coordinates. */
internal data class FaceGeometry(
    val across: FacePoint,
    val down: FacePoint,
    val cheek0: FacePoint,
    val cheek1: FacePoint,
    val eye0: FacePoint,
    val eye1: FacePoint,
    val eyeRadii: FacePoint,
    val forehead: FacePoint,
    val width: Float,
    val height: Float,
    val foreheadDepth: Float,
    val jaw0: FacePoint,
    val jaw1: FacePoint,
    val eyeVerticalRadii: FacePoint,
    val eyeGains: FacePoint,
    val foreheadGain: Float = 1f,
    val details: FaceDetails? = null
) {
    // Faster reacquisition on a cut or a jump to another face; don't warp the space between them.
    fun smoothTo(next: FaceGeometry, t: Float): FaceGeometry {
        if ((eye0 - next.eye0).length() > next.width * 0.3f ||
            (eye1 - next.eye1).length() > next.width * 0.3f) return next
        val blended = across.mix(next.across, t)
        val axis = blended * (1f / blended.length().coerceAtLeast(0.001f))
        val perpendicular = FacePoint(-axis.y, axis.x)
        return FaceGeometry(
            axis, perpendicular * if (perpendicular.dot(next.down) >= 0f) 1f else -1f,
            cheek0.mix(next.cheek0, t), cheek1.mix(next.cheek1, t),
            eye0.mix(next.eye0, t), eye1.mix(next.eye1, t), eyeRadii.mix(next.eyeRadii, t),
            forehead.mix(next.forehead, t), width + (next.width - width) * t,
            height + (next.height - height) * t, foreheadDepth + (next.foreheadDepth - foreheadDepth) * t,
            jaw0.mix(next.jaw0, t), jaw1.mix(next.jaw1, t), eyeVerticalRadii.mix(next.eyeVerticalRadii, t),
            eyeGains.mix(next.eyeGains, t),
            if (next.foreheadGain == 0f) 0f else foreheadGain + (next.foreheadGain - foreheadGain) * t,
            next.details?.let { details?.mix(it, t) ?: it }
        )
    }

    companion object {
        // Evenly spaced points around the MediaPipe face oval, clockwise from the forehead.
        val outlineIndices = intArrayOf(10, 332, 389, 454, 397, 377, 152, 148, 172, 234, 162, 103)
        private val indices = intArrayOf(
            33, 133, 362, 263, // eye corners
            159, 145, 386, 374, // upper and lower eyelids
            93, 323, 172, 397, 136, 365, // cheek and jaw contour
            152, 10, 105, 334, // chin, forehead, eyebrows
            2, 98, 327, 17 // nose base, nostril contour, lower lip
        )

        fun fromLandmarks(point: (Int) -> FacePoint): FaceGeometry? {
            val p = indices.map(point)
            if (p.any { !it.x.isFinite() || !it.y.isFinite() }) return null
            val eye0 = p[0].mix(p[1], 0.5f).mix(p[4].mix(p[5], 0.5f), 0.6f)
            val eye1 = p[2].mix(p[3], 0.5f).mix(p[6].mix(p[7], 0.5f), 0.6f)
            val between = eye1 - eye0
            val separation = between.length()
            if (separation < 0.012f) return null
            val across = between * (1f / separation)
            val perpendicular = FacePoint(-across.y, across.x)
            val top = p[15]
            val chin = p[14]
            val down = perpendicular * if ((chin - top).dot(perpendicular) > 0f) 1f else -1f
            val width = (p[9] - p[8]).dot(across)
            val height = (chin - top).dot(down)
            val brow = p[16].mix(p[17], 0.5f)
            val depth = (brow - top).dot(down)
            if (width < 0.035f || height < 0.045f || depth < height * 0.1f) return null
            val span0 = abs((p[1] - p[0]).dot(across)).coerceAtLeast(width * 0.035f)
            val span1 = abs((p[3] - p[2]).dot(across)).coerceAtLeast(width * 0.035f)
            val lid0 = abs((p[5] - p[4]).dot(down))
            val lid1 = abs((p[7] - p[6]).dot(down))
            fun radius(span: Float) = (span * 0.95f).coerceIn(width * 0.065f, width * 0.25f)
                .coerceAtMost(separation * 0.48f)
            fun heightRadius(span: Float, lid: Float, eye: FacePoint, eyebrow: FacePoint): Float {
                val radius = (span * 0.34f + lid * 0.72f).coerceIn(span * 0.36f, span * 0.65f)
                val browGap = (eye - eyebrow).dot(down)
                return if (browGap > span * 0.24f) minOf(radius, browGap * 0.92f) else radius
            }
            // Fully open eyes get the requested strength; a blink or a foreshortened far eye
            // still reduces it. Smooth the opening response to avoid a jump when unblinking.
            fun eyeGain(span: Float, lid: Float): Float {
                val opening = ((lid / span - 0.055f) / 0.12f).coerceIn(0f, 1f)
                return opening * opening * (3f - 2f * opening) * (span / (width * 0.14f)).coerceIn(0.3f, 1f)
            }
            return FaceGeometry(
                across, down, p[8], p[9], eye0, eye1, FacePoint(radius(span0), radius(span1)),
                top + down * (depth * 0.18f), width, height, depth.coerceAtMost(height * 0.42f),
                p[10].mix(p[12], 0.45f), p[11].mix(p[13], 0.45f),
                FacePoint(heightRadius(span0, lid0, eye0, p[16]), heightRadius(span1, lid1, eye1, p[17])),
                FacePoint(eyeGain(span0, lid0), eyeGain(span1, lid1)),
                details = FaceDetails(p[18], FacePoint((p[18] - p[19]).dot(across),
                    (p[20] - p[18]).dot(across)), p[21], chin)
            )
        }
    }
}

/**
 * Bitmap.copyPixelsFromBuffer takes the first GL readback row as bitmap y=0. Map that top-left
 * coordinate system back to CameraX's logical (bottom-left) texture coordinates, undoing rotation.
 * Composing this with SurfaceTexture's transform gives the exact UV used by both shader outputs.
 */
internal fun bitmapToBufferMatrix(rotation: Int) = FloatArray(16).apply {
    this[10] = 1f
    this[15] = 1f
    when (rotation) {
        90 -> { this[1] = 1f; this[4] = 1f }
        180 -> { this[0] = -1f; this[5] = 1f; this[12] = 1f }
        270 -> { this[1] = -1f; this[4] = -1f; this[12] = 1f; this[13] = 1f }
        else -> { this[0] = 1f; this[5] = -1f; this[13] = 1f }
    }
}
