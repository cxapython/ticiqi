// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

internal object VideoBeauty {
    const val OFF = 0
    const val MAX = 100

    fun levels(settings: BeautySettings) = Levels(
        unsigned(settings.skin), whitening(settings), unsigned(settings.ruddy),
        settings.temperature.coerceIn(-MAX, MAX) / MAX.toFloat(),
    )

    // Preserve the saved slider response; the profile selects a single color stage below.
    // Both profiles span [0, 1]; Classic gets more lift at intermediate slider positions.
    private fun whitening(settings: BeautySettings): Float {
        val linear = unsigned(settings.brighten)
        if (!settings.classicWhitening) return linear
        val remaining = 1f - linear
        return 1f - remaining * remaining * remaining
    }

    private fun unsigned(level: Int) = level.coerceIn(OFF, MAX) / MAX.toFloat()

    data class Levels(val smooth: Float, val whiten: Float, val ruddy: Float, val temperature: Float) {
        fun upload(location: Int) = android.opengl.GLES20.glUniform4f(location, smooth, whiten, ruddy, temperature)
    }

    fun fragmentShader(
        level: Int, sampler: String, coord: String, width: Int, height: Int,
        reshape: Boolean = false, adjustableSkin: Boolean = false, mtMask: Boolean = false,
        mtRtSource: Boolean = false, texture2DInput: Boolean = false
    ): String {
        val strength = unsigned(level)
        val skinLevel = if (adjustableSkin) "uSkinLevels.x" else strength.toString()
        val brightLevel = if (adjustableSkin) "uSkinLevels.y" else strength.toString()
        val ruddyLevel = if (adjustableSkin) "uSkinLevels.z" else "0.0"
        val temperature = if (adjustableSkin) "uSkinLevels.w" else "0.0"
        // Scale the radius with the input, not the output: Preview and Recorder sample the same
        // camera texture even when their crops/orientations are different.
        val radiusPx = minOf(width, height) * (if (adjustableSkin) 0.056f else 0.0042f)
        val stepX = radiusPx / width
        val stepY = radiusPx / height
        val scaleX = width.toFloat() / minOf(width, height)
        val scaleY = height.toFloat() / minOf(width, height)
        val sourceUv = if (reshape) "reshape($coord, vec2($scaleX, $scaleY))" else coord
        val rawFrame = if (reshape) """
            if (uRawFrame > 0.5) {
                gl_FragColor = vec4(texture2D($sampler, $coord).rgb, 1.0);
                return;
            }
        """.trimIndent() else ""
        // M3a: when the MT render chain feeds the frame, the main source is the
        // engine's output texture (uMtTex, unit 2) instead of the camera OES texture.
        val mainSrc = if (mtRtSource) "uMtTex" else sampler
        return """
            ${if (texture2DInput) "" else "#extension GL_OES_EGL_image_external : require"}
#ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
#else
            precision mediump float;
#endif
            varying vec2 $coord;
            uniform ${if (texture2DInput) "sampler2D" else "samplerExternalOES"} $sampler;
            ${if (mtRtSource) "uniform sampler2D uMtTex;" else ""}
            ${if (reshape) FaceWarp.fragment else ""}
            ${if (adjustableSkin && !mtRtSource) "uniform vec4 uSkinLevels; uniform vec4 uToneCheeks; uniform float uToneRadius;" else ""}
            ${if (mtMask && !mtRtSource) """
            uniform sampler2D uMask;
            uniform vec3 uMaskX;
            uniform vec3 uMaskY;
            uniform float uMaskEnabled;
            uniform float uMaskMotionGuard;
            """.trimIndent() else ""}

            vec4 sampleSrc(vec2 pos) {
                return texture2D($mainSrc, pos);
            }

            // Edge-aware blend adapted from GPUPixel's beauty face unit (see third-party notice).
            vec4 tap(vec2 pos, vec3 center, float spatial) {
                vec3 c = sampleSrc(pos).rgb;
                vec3 d = c - center;
                float w = spatial / (1.0 + ${if (adjustableSkin) "36.0" else "80.0"} * dot(d, d));
                ${if (adjustableSkin) """
                // A distant tap can land on a silvery frame reflection. Keep bright
                // highlights that have lost the center skin chroma out of its average.
                float lostWarmth = d.b - d.r;
                w *= 1.0 - smoothstep(0.075, 0.16, lostWarmth) * step(0.0, dot(d, vec3(0.299, 0.587, 0.114)));
                """.trimIndent() else ""}
                return vec4(c * w, w);
            }

            void main() {
                $rawFrame
                vec2 uv = $sourceUv;
                vec3 c = sampleSrc(uv).rgb;
                ${if (mtRtSource) "gl_FragColor = vec4(c, 1.0);" else """
                if (max(max($skinLevel, $brightLevel), max($ruddyLevel, abs($temperature))) <= 0.0) {
                    gl_FragColor = vec4(c, 1.0);
                    return;
                }
                float y = dot(c, vec3(0.299, 0.587, 0.114));
                float warm = c.r - c.b;
                // Fallback is only a color estimate. Reject low-chroma warm grays.
                float skin = smoothstep(${if (adjustableSkin) "0.075, 0.135" else "0.015, 0.097"}, warm)
                    * (1.0 - smoothstep(0.31, 0.53, warm))
                    * smoothstep(-0.025, 0.034, c.r - c.g)
                    * (1.0 - smoothstep(0.13, 0.29, c.r - c.g))
                    * smoothstep(0.09, 0.23, y) * (1.0 - smoothstep(0.79, 0.98, y));
                ${if (adjustableSkin) "float toneSkin = skin;" else ""}
                ${if (mtMask && !mtRtSource) """
                // Use the segment instead of the color guess when present. Off-image
                // samples must not inherit the mask's clamped border pixels.
                if (uMaskEnabled > 0.5) {
                    vec3 mp = vec3(uv, 1.0);
                    vec2 p = vec2(dot(uMaskX, mp), dot(uMaskY, mp));
                    float inside = step(0.0, min(p.x, p.y)) * step(max(p.x, p.y), 1.0);
                    float colorEstimate = skin;
                    vec3 maskData = texture2D(uMask, p).rgb;
                    skin = inside * smoothstep(0.20, 0.78, maskData.r);
                    if (uMaskMotionGuard > 0.5) {
                        vec2 evidence = maskData.gb;
                        ${SkinMaskMotion.MATCH_WEIGHT}
                        skin = mix(skin, colorEstimate, rejectWeight);
                    }
                    ${if (adjustableSkin) "toneSkin = min(toneSkin, skin);" else ""}
                }
                // Bright speculars, eye whites, and very dark details should not be smoothed.
                skin *= smoothstep(0.30, 0.72, y) * (1.0 - smoothstep(0.88, 0.99, y));
                """.trimIndent() else ""}
                if ($skinLevel > 0.0 && skin > 0.015) {
                    vec2 x = vec2($stepX, 0.0);
                    vec2 v = vec2(0.0, $stepY);
                    vec4 sum = vec4(c * 0.25, 0.25);
                    sum += tap(uv + x, c, 0.125);
                    sum += tap(uv - x, c, 0.125);
                    sum += tap(uv + v, c, 0.125);
                    sum += tap(uv - v, c, 0.125);
                    sum += tap(uv + x + v, c, 0.0625);
                    sum += tap(uv - x + v, c, 0.0625);
                    sum += tap(uv + x - v, c, 0.0625);
                    sum += tap(uv - x - v, c, 0.0625);
                    ${if (adjustableSkin) """
                    float remaining = 1.0 - $skinLevel;
                    float strength = 1.0 - remaining * remaining * remaining;
                    // Too few nearby colors agree: keep the edge rather than smearing it.
                    strength *= mix(0.75, 1.0, smoothstep(0.28, 0.62, sum.a));
                    """.trimIndent() else "float strength = 0.88 * $skinLevel;"}
                    c = mix(c, sum.rgb / sum.a, strength * skin);
                }
                ${if (adjustableSkin) """
                if (uToneRadius == 0.0) {
                    c += 0.42 * $brightLevel * skin * c * (1.0 - c);
                } else if (uToneRadius > 0.0) {
                    vec2 q = uv * vec2($scaleX, $scaleY);
                    float d = min(distance(q, uToneCheeks.xy), distance(q, uToneCheeks.zw));
                    float cheek = 1.0 - smoothstep(0.65, 1.0, d / uToneRadius);
                    float luma = dot(c, vec3(0.299, 0.587, 0.114));
                    float mid = smoothstep(0.16, 0.27, luma) * (1.0 - smoothstep(0.78, 0.91, luma));
                    float weight = $brightLevel * cheek * toneSkin * mid;
                    // A neutral-axis chroma contraction preserves luma independently of the lift.
                    c += weight * (vec3(0.47 * luma * (1.0 - luma)) - 0.30 * (c - vec3(luma)));
                }
                """.trimIndent() else "c += 0.42 * $brightLevel * mix(0.28, 1.0, skin) * c * (1.0 - c);"}
                // Add a restrained red tint only on skin. Color temperature is a separate,
                // signed whole-frame red/blue balance with neutral zero and soft highlights.
                c += $ruddyLevel * skin * vec3(0.20, -0.055, -0.085) * c * (1.0 - c);
                c += $temperature * vec3(0.24, 0.0, -0.30) * c * (1.0 - c);
                gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
                """.trimIndent()}
            }
        """.trimIndent()
    }

}
