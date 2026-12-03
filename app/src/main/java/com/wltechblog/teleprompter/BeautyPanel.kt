// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.wltechblog.teleprompter.databinding.DialogVideoBeautyBinding

/** Updates all controls, including the hidden tab, before a preset is sent to the renderer. */
internal class BeautyPanel(private val controls: DialogVideoBeautyBinding, onEdit: () -> Unit) {
    private class BeautySlider(val slider: SeekBar, val value: TextView, val offset: Int = 0,
        val negativeDescription: Int = R.string.beauty_chin_shorter,
        val positiveDescription: Int = R.string.beauty_chin_longer,
        val get: (BeautySettings) -> Int) {
        private fun render(level: Int) {
            value.text = if (offset > 0 && level > 0) "+$level" else level.toString()
            val description = if (offset == 0 || level == 0) level.toString() else slider.context.getString(
                if (level < 0) negativeDescription else positiveDescription, kotlin.math.abs(level))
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

        fun setEnabled(enabled: Boolean) {
            slider.isEnabled = enabled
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
            BeautySlider(ruddyStrength, ruddyValue, get = BeautySettings::ruddy),
            BeautySlider(temperatureStrength, temperatureValue, VideoBeauty.MAX,
                R.string.beauty_temperature_cool, R.string.beauty_temperature_warm, BeautySettings::temperature),
            BeautySlider(slimStrength, slimValue, get = BeautySettings::slim),
            BeautySlider(eyesStrength, eyesValue, get = BeautySettings::eyes),
            BeautySlider(foreheadStrength, foreheadValue, get = BeautySettings::forehead),
            BeautySlider(noseStrength, noseValue, get = BeautySettings::nose),
            BeautySlider(chinStrength, chinValue, VideoBeauty.MAX, get = BeautySettings::chin),
            BeautySlider(jawStrength, jawValue, get = BeautySettings::jaw)
        )
    }

    init { sliders.forEach { it.bind(onEdit) } }

    private var classicWhitening = false

    fun display(settings: BeautySettings) {
        classicWhitening = settings.classicWhitening
        val label = if (classicWhitening) R.string.beauty_classic_bright else R.string.beauty_bright
        controls.brightLabel.setText(label)
        controls.brightStrength.contentDescription = controls.root.context.getString(label)
        sliders.forEach { it.display(settings) }
    }

    fun setEnabled(enabled: Boolean) = sliders.forEach { it.setEnabled(enabled) }

    fun selection() = with(controls) {
        BeautySettings(
            skin = beautyStrength.progress, brighten = brightStrength.progress, slim = slimStrength.progress,
            eyes = eyesStrength.progress, forehead = foreheadStrength.progress, nose = noseStrength.progress,
            chin = chinStrength.progress - VideoBeauty.MAX, jaw = jawStrength.progress,
            ruddy = ruddyStrength.progress, temperature = temperatureStrength.progress - VideoBeauty.MAX,
            classicWhitening = classicWhitening
        )
    }
}
