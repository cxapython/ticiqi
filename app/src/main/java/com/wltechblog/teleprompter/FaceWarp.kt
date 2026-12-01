// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.opengl.GLES20

/** Uniforms of the shared CameraX program. Use inverse warps so every output pixel has a source. */
internal class FaceWarp {
    private val program = IntArray(1).also {
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, it, 0)
    }[0]
    private val raw = location("uRawFrame")
    private val skin = location("uSkinLevels")
    private val strength = location("uReshape")
    private val detailsStrength = location("uReshapeDetails")
    private val nose = location("uNose")
    private val mouthChin = location("uMouthChin")
    private val acrossDown = location("uAcrossDown")
    private val cheeks = location("uCheeks")
    private val jaws = location("uJaws")
    private val eyeGains = location("uEyeGains")
    private val eyes = location("uEyes")
    private val eyeRadii = location("uEyeRadii")
    private val forehead = location("uForehead")
    private val faceSize = location("uFaceSize")

    private fun location(name: String) = GLES20.glGetUniformLocation(program, name)

    fun rawFrame(rawFrame: Boolean) = GLES20.glUniform1f(raw, if (rawFrame) 1f else 0f)

    fun apply(face: FaceGeometry?, settings: BeautySettings, gain: Float) {
        GLES20.glUniform2f(skin, settings.skin / VideoBeauty.MAX.toFloat(), settings.brighten / VideoBeauty.MAX.toFloat())
        if (face == null || gain <= 0.001f) {
            GLES20.glUniform3f(strength, 0f, 0f, 0f)
            GLES20.glUniform3f(detailsStrength, 0f, 0f, 0f)
            return
        }
        fun uploadPair(location: Int, first: FacePoint, second: FacePoint) =
            GLES20.glUniform4f(location, first.x, first.y, second.x, second.y)
        uploadPair(acrossDown, face.across, face.down)
        uploadPair(cheeks, face.cheek0, face.cheek1)
        uploadPair(jaws, face.jaw0, face.jaw1)
        uploadPair(eyes, face.eye0, face.eye1)
        GLES20.glUniform4f(eyeRadii, face.eyeRadii.x, face.eyeVerticalRadii.x,
            face.eyeRadii.y, face.eyeVerticalRadii.y)
        GLES20.glUniform2f(eyeGains, face.eyeGains.x, face.eyeGains.y)
        GLES20.glUniform2f(forehead, face.forehead.x, face.forehead.y)
        GLES20.glUniform3f(faceSize, face.width, face.height, face.foreheadDepth)
        val scale = gain / VideoBeauty.MAX
        GLES20.glUniform3f(strength, settings.slim * scale, settings.eyes * scale, settings.forehead * scale * face.foreheadGain)
        val details = face.details
        if (details != null && (settings.nose > 0 || settings.chin != 0 || settings.jaw > 0)) {
            uploadPair(nose, details.noseBase, details.wings)
            uploadPair(mouthChin, details.mouth, details.chin)
            GLES20.glUniform3f(detailsStrength, settings.nose * scale, settings.chin * scale, settings.jaw * scale)
        } else {
            GLES20.glUniform3f(detailsStrength, 0f, 0f, 0f)
        }
    }

    companion object {
        val fragment = """
            uniform float uRawFrame;
            uniform vec3 uReshape;
            uniform vec3 uReshapeDetails;
            uniform vec4 uNose;
            uniform vec4 uMouthChin;
            uniform vec4 uAcrossDown;
            uniform vec4 uCheeks;
            uniform vec4 uJaws;
            uniform vec4 uEyes;
            uniform vec4 uEyeRadii;
            uniform vec2 uEyeGains;
            uniform vec2 uForehead;
            uniform vec3 uFaceSize;

            float region(vec2 delta, vec2 radii) {
                vec2 p = vec2(dot(delta, uAcrossDown.xy), dot(delta, uAcrossDown.zw)) / radii;
                float s = max(0.0, 1.0 - dot(p, p));
                return s * s;
            }

            vec2 enlargeEye(vec2 d, vec2 radii) {
                vec2 local = vec2(dot(d, uAcrossDown.xy), dot(d, uAcrossDown.zw));
                // Keep enough displacement at the corners and lids, not just at the iris.
                // The monotone weighted inverse scale blends continuously to the untouched skin.
                float weight = 1.0 - smoothstep(0.30, 1.0, length(local / radii));
                return (uAcrossDown.xy * (local.x * 0.68)
                    + uAcrossDown.zw * (local.y * 0.80)) * weight;
            }

            float slimSide(vec2 p, vec2 cheek, vec2 jaw, vec2 middle, float side) {
                float width = uFaceSize.x;
                float height = uFaceSize.y;
                float down = dot(p - cheek, uAcrossDown.zw);
                float jawY = max(dot(jaw - cheek, uAcrossDown.zw), height * 0.07);
                float cheekToJaw = clamp(down / jawY, 0.0, 1.0);
                float taper = smoothstep(-height * 0.19, 0.0, down)
                    * (1.0 - smoothstep(jawY, jawY + height * 0.19, down));
                float edge = side * dot(mix(cheek, jaw, cheekToJaw) - middle, uAcrossDown.xy);
                // Keep a central strip immobile, including the nose and mouth. A far-side
                // contour foreshortened by head rotation consequently moves less.
                float protectedCenter = 0.13 * width;
                float shift = min(width * mix(0.081, 0.109, cheekToJaw), max(0.0, edge - protectedCenter) * 0.45)
                    * taper * uReshape.x;
                if (shift <= 0.0) return 0.0;
                float destination = edge - shift;
                float fromEdge = side * dot(p - middle, uAcrossDown.xy) - destination;
                // The inverse map samples the actual contour at its new position. The outside
                // falloff stays wider than 1.5*shift, keeping the map monotonic at full strength.
                float inner = min(0.15 * width, max(0.001, destination - protectedCenter));
                float weight = fromEdge > 0.0
                    ? 1.0 - smoothstep(0.0, 0.23 * width, fromEdge)
                    : 1.0 - smoothstep(0.0, inner, -fromEdge);
                return side * shift * weight;
            }

            // Inverse-map each nose wing toward the center while leaving the bridge and mouth fixed.
            float narrowNose(vec2 p) {
                vec2 offset = p - uNose.xy;
                float x = dot(offset, uAcrossDown.xy);
                float y = dot(offset, uAcrossDown.zw);
                float wing = x < 0.0 ? uNose.z : uNose.w;
                if (wing < 0.026 * uFaceSize.x || wing > 0.26 * uFaceSize.x) return 0.0;
                float taper = 1.0 - smoothstep(0.012, 0.087, abs(y) / uFaceSize.y);
                float shift = 0.30 * wing * taper * uReshapeDetails.x;
                float destination = wing - shift;
                float fromEdge = abs(x) - destination;
                float weight = fromEdge < 0.0
                    ? smoothstep(0.0, destination, abs(x))
                    : 1.0 - smoothstep(0.0, 1.05 * wing, fromEdge);
                return sign(x) * shift * weight;
            }

            // Signed chin length, anchored below the lower lip (not on the mouth).
            float lengthenChin(vec2 p) {
                vec2 relative = p - uMouthChin.xy;
                float gap = dot(uMouthChin.zw - uMouthChin.xy, uAcrossDown.zw);
                if (gap < uFaceSize.y * 0.06 || gap > uFaceSize.y * 0.40) return 0.0;
                float shift = gap * 0.27 * uReshapeDetails.y;
                float y = dot(relative, uAcrossDown.zw);
                float x = abs(dot(relative, uAcrossDown.xy));
                float dest = gap + shift;
                float vertical = smoothstep(gap * 0.14, dest, y) * (1.0 - smoothstep(dest, dest + 0.62 * gap, y));
                return -shift * vertical * (1.0 - smoothstep(0.07, 0.31, x / uFaceSize.x));
            }

            // A separate lower-jaw control; the cheeks and central mouth stay anchored.
            float narrowJaw(vec2 p, vec2 jaw, float side) {
                float width = uFaceSize.x;
                float height = uFaceSize.y;
                float y = dot(p - jaw, uAcrossDown.zw);
                float mouthY = dot(p - uMouthChin.xy, uAcrossDown.zw);
                float taper = smoothstep(-0.115, -0.008, y / height) * (1.0 - smoothstep(0.04, 0.16, y / height))
                    * smoothstep(-0.023, 0.026, mouthY / height);
                float edge = side * dot(jaw - uMouthChin.xy, uAcrossDown.xy);
                float shift = min(0.081 * width, 0.42 * max(0.0, edge - 0.205 * width)) * taper * uReshapeDetails.z;
                if (shift <= 0.0) return 0.0;
                float x = side * dot(p - uMouthChin.xy, uAcrossDown.xy);
                float dest = edge - shift;
                float inner = min(0.14 * width, max(0.001, dest - 0.205 * width));
                float weight = x >= dest ? 1.0 - smoothstep(0.0, 0.21 * width, x - dest)
                    : smoothstep(dest - inner, dest, x);
                return side * shift * weight;
            }

            vec2 reshape(vec2 uv, vec2 aspect) {
                if (max(max(uReshape.x, uReshape.y), uReshape.z) <= 0.0
                    && max(max(uReshapeDetails.x, abs(uReshapeDetails.y)), uReshapeDetails.z) <= 0.0) return uv;
                vec2 p = uv * aspect;
                // Most pixels are not near the face. Keep the multi-point work out of the background.
                vec2 middle = (uEyes.xy + uEyes.zw) * 0.5;
                vec2 faceDelta = p - middle;
                if (abs(dot(faceDelta, uAcrossDown.xy)) > uFaceSize.x * 0.88
                    || abs(dot(faceDelta, uAcrossDown.zw)) > uFaceSize.y * 0.98) return uv;
                vec2 delta = vec2(0.0);
                float sides = 0.0;
                if (uReshape.x > 0.0) {
                    float left = slimSide(p, uCheeks.xy, uJaws.xy, middle, -1.0);
                    float right = slimSide(p, uCheeks.zw, uJaws.zw, middle, 1.0);
                    sides = left + right;
                }
                if (uReshapeDetails.z > 0.0) {
                    sides += narrowJaw(p, uJaws.xy, -1.0) + narrowJaw(p, uJaws.zw, 1.0);
                }
                delta += uAcrossDown.xy * clamp(sides, -0.126 * uFaceSize.x, 0.126 * uFaceSize.x);
                if (uReshapeDetails.x > 0.0) delta += uAcrossDown.xy * narrowNose(p);
                if (abs(uReshapeDetails.y) > 0.0) delta += uAcrossDown.zw * lengthenChin(p);
                if (uReshape.y > 0.0) {
                    delta -= (enlargeEye(p - uEyes.xy, uEyeRadii.xy) * uEyeGains.x
                        + enlargeEye(p - uEyes.zw, uEyeRadii.zw) * uEyeGains.y) * uReshape.y;
                }
                if (uReshape.z > 0.0) {
                    // Move the upper forehead toward the brow, leaving the brow and eyes anchored.
                    vec2 radii = vec2(uFaceSize.x * 0.45, max(0.77 * uFaceSize.z, uFaceSize.y * 0.13));
                    vec2 offset = p - uForehead;
                    // Taper rapidly toward the brow when the measured hairline sits lower.
                    radii.y *= mix(1.0, 0.72, step(0.0, dot(offset, uAcrossDown.zw)));
                    float top = region(offset, radii);
                    delta -= uAcrossDown.zw * (top * min(0.061 * uFaceSize.y, 0.34 * radii.y) * uReshape.z);
                }
                return clamp(uv + delta / aspect, vec2(0.0), vec2(1.0));
            }
        """.trimIndent()
    }
}
