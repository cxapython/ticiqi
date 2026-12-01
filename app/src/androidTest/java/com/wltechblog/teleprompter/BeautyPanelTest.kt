// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.ViewCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.databinding.DialogVideoBeautyBinding
import org.junit.Assert.assertEquals
import org.junit.Test

class BeautyPanelTest {
    @Test fun presetAndCancelRefreshHiddenControlsWithoutIntermediateEdits() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_Teleprompter_Camera)
            val ui = DialogVideoBeautyBinding.inflate(LayoutInflater.from(context))
            var edits = 0
            val panel = BeautyPanel(ui) { edits++ }
            val previous = BeautySettings(skin = 77, slim = 32, forehead = 100, chin = -42)
            panel.display(previous)
            ui.beautyShapeControls.visibility = View.GONE
            panel.display(BeautySettings.Natural)
            assertEquals(BeautySettings.Natural, panel.selection())
            assertEquals(listOf("26", "22", "16", "13", "0", "10", "0", "8"),
                listOf(ui.beautyLevelValue, ui.brightValue, ui.slimValue, ui.eyesValue, ui.foreheadValue,
                    ui.noseValue, ui.chinValue, ui.jawValue).map { it.text.toString() })
            assertEquals("0", ViewCompat.getStateDescription(ui.chinStrength).toString())
            panel.display(previous)
            assertEquals(previous, panel.selection())
            assertEquals("-42", ui.chinValue.text.toString())
            assertEquals(0, edits)
        }
    }
}
