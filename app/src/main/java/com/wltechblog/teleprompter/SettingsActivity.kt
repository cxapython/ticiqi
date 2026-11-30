// Copyright (C) 2026 Josh at WLTechBlog
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.

package com.wltechblog.teleprompter

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.wltechblog.teleprompter.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setAccessibilityHeading(binding.fontPreviewTitle, true)
        binding.fontPreviewFrame.clipToOutline = true
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setHomeActionContentDescription(R.string.navigate_back)
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        binding.fontSizeSeekBar.bind(prefs.getInt(KEY_FONT_SIZE, DEFAULT_FONT_SIZE) - MIN_FONT_SIZE_SP) { value, user ->
            val size = value + MIN_FONT_SIZE_SP
            val label = getString(R.string.font_size_value, size)
            binding.fontSizeValue.text = label
            ViewCompat.setStateDescription(binding.fontSizeSeekBar, label)
            binding.fontPreview.textSize = size.toFloat()
            if (user) prefs.edit().putInt(KEY_FONT_SIZE, size).apply()
        }
        binding.defaultSpeedSeekBar.bind(prefs.getInt(KEY_DEFAULT_SPEED, DEFAULT_SPEED) - 1) { value, user ->
            val speed = value + 1
            val label = getString(R.string.speed_value, speed)
            binding.defaultSpeedValue.text = label
            ViewCompat.setStateDescription(binding.defaultSpeedSeekBar, label)
            if (user) prefs.edit().putInt(KEY_DEFAULT_SPEED, speed).apply()
        }
        binding.opacitySeekBar.bind(prefs.getInt(KEY_OPACITY, DEFAULT_OPACITY)) { value, user ->
            val label = getString(R.string.percentage, value)
            binding.opacityValue.text = label
            ViewCompat.setStateDescription(binding.opacitySeekBar, label)
            binding.fontPreview.setBackgroundColor(promptTint(value))
            if (user) prefs.edit().putInt(KEY_OPACITY, value).apply()
        }
        binding.smallPreviewSwitch.isChecked = prefs.getBoolean(KEY_SMALL_PREVIEW, false)
        binding.smallPreviewSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_SMALL_PREVIEW, checked).apply()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    companion object {
        const val PREFS_NAME = "teleprompter_prefs"
        const val KEY_FONT_SIZE = "font_size"
        const val KEY_DEFAULT_SPEED = "default_speed"
        const val KEY_SMALL_PREVIEW = "small_preview"
        const val KEY_OPACITY = "prompt_opacity"
        const val DEFAULT_FONT_SIZE = 24
        const val DEFAULT_SPEED = 30
        const val MIN_FONT_SIZE_SP = 12
        const val DEFAULT_OPACITY = 70
    }
}

internal fun promptTint(opacity: Int): Int = Color.argb(opacity.coerceIn(0, 100) * 255 / 100, 0, 0, 0)

internal fun SeekBar.bind(initial: Int, change: (Int, Boolean) -> Unit) {
    progress = initial.coerceIn(0, max)
    change(progress, false)
    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = change(progress, fromUser)
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    })
}
