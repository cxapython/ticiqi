// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.Context
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.io.Closeable
import kotlin.math.abs

/** Owned by the inference worker. Only 2–3 masks/s; the camera and encoder never wait for it. */
internal class ForeheadSegmenter(context: Context) : Closeable {
    private val segmenter = ImageSegmenter.createFromOptions(context,
        ImageSegmenter.ImageSegmenterOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hair_segmenter.tflite").build())
            .setRunningMode(RunningMode.VIDEO)
            .setOutputCategoryMask(true)
            .setOutputConfidenceMasks(false)
            .build()
    )

    fun measure(input: MPImage, uv: FloatArray, sx: Float, sy: Float, timeMs: Long, face: FaceGeometry): HairlineGuide {
        // Invert the upright bitmap -> metric camera-UV transform used by the face landmarks.
        val det = uv[0] * uv[5] - uv[1] * uv[4]
        if (abs(det) < 0.001f) return HairlineGuide.ESTIMATE
        val mask = segmenter.segmentForVideo(input, timeMs).categoryMask().orElse(null)
            ?: return HairlineGuide.ESTIMATE
        mask.use {
            val data = ByteBufferExtractor.extract(it)
            val width = it.width
            val height = it.height
            return HairlineGuide.fromMask(face) { p ->
                val u = p.x / sx - uv[12]
                val v = p.y / sy - uv[13]
                val x = (uv[5] * u - uv[4] * v) / det
                val y = (uv[0] * v - uv[1] * u) / det
                if (x < 0f || x >= 1f || y < 0f || y >= 1f) null
                else data.get((y * height).toInt() * width + (x * width).toInt()).toInt() == 1
            }
        }
    }

    override fun close() = segmenter.close()
}
