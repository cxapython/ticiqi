// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.wltechblog.teleprompter.databinding.DialogVideoBeautyBinding

/** Updates all controls, including the hidden tab, before a preset is sent to the renderer. */
internal class BeautyPanel(private val controls: DialogVideoBeautyBinding, onEdit: () -> Unit) {
    private class BeautySlider(val slider: SeekBar, val value: TextView, val offset: Int = 0,
        val get: (BeautySettings) -> Int) {
        private fun render(level: Int) {
            value.text = if (offset > 0 && level > 0) "+$level" else level.toString()
            val description = if (offset == 0 || level == 0) level.toString() else slider.context.getString(
                if (level < 0) R.string.beauty_chin_shorter else R.string.beauty_chin_longer, kotlin.math.abs(level))
            ViewCompat.setStateDescription(slider, description)
        }

        fun bind(onEdit: () -> Unit) {
            slider.max = VideoBeauty.MAX + offset
            slider.isSaveEnabled = false
            slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, raw: Int, fromUser: Boolean) {
                    if (fromUser) {
                        render(raw - offset)
                        onEdit()
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }

        fun display(settings: BeautySettings) {
            slider.progress = get(settings) + offset
            render(slider.progress - offset)
        }
    }

    private val sliders = with(controls) {
        listOf(
            BeautySlider(beautyStrength, beautyLevelValue, get = BeautySettings::skin),
            BeautySlider(brightStrength, brightValue, get = BeautySettings::brighten),
            BeautySlider(slimStrength, slimValue, get = BeautySettings::slim),
            BeautySlider(eyesStrength, eyesValue, get = BeautySettings::eyes),
            BeautySlider(foreheadStrength, foreheadValue, get = BeautySettings::forehead),
            BeautySlider(noseStrength, noseValue, get = BeautySettings::nose),
            BeautySlider(chinStrength, chinValue, VideoBeauty.MAX, BeautySettings::chin),
            BeautySlider(jawStrength, jawValue, get = BeautySettings::jaw)
        )
    }

    init { sliders.forEach { it.bind(onEdit) } }

    fun display(settings: BeautySettings) = sliders.forEach { it.display(settings) }

    fun selection() = with(controls) {
        BeautySettings(
            skin = beautyStrength.progress, brighten = brightStrength.progress, slim = slimStrength.progress,
            eyes = eyesStrength.progress, forehead = foreheadStrength.progress, nose = noseStrength.progress,
            chin = chinStrength.progress - VideoBeauty.MAX, jaw = jawStrength.progress
        )
    }
}
