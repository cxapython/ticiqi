// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter.mtlab

import com.wltechblog.teleprompter.FaceWarp

// Frozen test reference from git show 8123c7a:.../VideoBeauty.kt. Not in the app APK.

internal object LegacyMotionSkin {
    const val OFF = 0
    const val MAX = 100

    fun fragmentShader(
        level: Int, sampler: String, coord: String, width: Int, height: Int,
        reshape: Boolean = false, adjustableSkin: Boolean = false
    ): String {
        val strength = level.coerceIn(OFF, MAX) / MAX.toFloat()
        val skinLevel = if (adjustableSkin) "uSkinLevels.x" else strength.toString()
        val brightLevel = if (adjustableSkin) "uSkinLevels.y" else strength.toString()
        // Scale the radius with the input, not the output: Preview and Recorder sample the same
        // camera texture even when their crops/orientations are different.
        val radiusPx = minOf(width, height) * 0.0042f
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
        return """
            #extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
#else
            precision mediump float;
#endif
            varying vec2 $coord;
            uniform samplerExternalOES $sampler;
            ${if (reshape) FaceWarp.fragment else ""}
            ${if (adjustableSkin) "uniform vec2 uSkinLevels;" else ""}

            // Edge-aware blend adapted from GPUPixel's beauty face unit (see third-party notice).
            vec4 tap(vec2 pos, vec3 center, float spatial) {
                vec3 c = texture2D($sampler, pos).rgb;
                vec3 d = c - center;
                float w = spatial / (1.0 + 80.0 * dot(d, d));
                return vec4(c * w, w);
            }

            void main() {
                $rawFrame
                vec2 uv = $sourceUv;
                vec3 c = texture2D($sampler, uv).rgb;
                if (max($skinLevel, $brightLevel) <= 0.0) {
                    gl_FragColor = vec4(c, 1.0);
                    return;
                }
                float y = dot(c, vec3(0.299, 0.587, 0.114));
                float warm = c.r - c.b;
                // An approximate skin-tone mask, not face or identity detection.
                float skin = smoothstep(0.015, 0.097, warm)
                    * (1.0 - smoothstep(0.31, 0.53, warm))
                    * smoothstep(-0.025, 0.034, c.r - c.g)
                    * (1.0 - smoothstep(0.13, 0.29, c.r - c.g))
                    * smoothstep(0.09, 0.23, y) * (1.0 - smoothstep(0.79, 0.98, y));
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
                    c = mix(c, sum.rgb / sum.a, 0.88 * $skinLevel * skin);
                }
                // Lift midtones without clipping highlights or pushing the whites to a new hue.
                c += 0.42 * $brightLevel * mix(0.28, 1.0, skin) * c * (1.0 - c);
                gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
            }
        """.trimIndent()
    }

}
