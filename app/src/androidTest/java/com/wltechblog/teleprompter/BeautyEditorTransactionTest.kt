// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BeautyEditorTransactionTest {
    @Test fun naturalPreviewCancelsToCustomValuesAndOnlyApplyPersists() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("video_beauty", Context.MODE_PRIVATE)
        val original = prefs.all
        val keys = listOf("level", "brighten", "slim", "eyes", "forehead", "nose", "chin", "jaw")
        val labels = listOf(R.id.beautyLevelValue, R.id.brightValue, R.id.slimValue, R.id.eyesValue,
            R.id.foreheadValue, R.id.noseValue, R.id.chinValue, R.id.jawValue)
        val custom = listOf(77, 48, 32, 21, 100, 7, -42, 3)
        val natural = listOf(26, 22, 16, 13, 0, 10, 0, 8)
        fun MainActivity.click(id: Int) {
            val view = findViewById<View>(id)
            assertTrue(resources.getResourceEntryName(id), view.isShown && view.isEnabled)
            view.performClick() // Toggle buttons can handle their own state without an OnClickListener.
        }
        fun MainActivity.checkEditor(values: List<Int>, outline: Boolean) {
            assertTrue(findViewById<View>(R.id.beautyConfirm).isShown)
            assertEquals(values, labels.map { findViewById<TextView>(it).text.toString().toInt() })
            assertEquals(outline, findViewById<android.widget.CompoundButton>(R.id.beautyOutline).isChecked)
        }
        fun open(scenario: ActivityScenario<MainActivity>) {
            val deadline = SystemClock.elapsedRealtime() + 15000
            do {
                var ready = false
                scenario.onActivity { a ->
                    ready = a.findViewById<View>(R.id.beautyButton).isEnabled
                    if (ready) a.click(R.id.beautyButton)
                }
                if (ready) return
                SystemClock.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            fail("Camera did not enable the beauty editor")
        }
        try {
            assertTrue(prefs.edit().apply {
                keys.zip(custom).forEach { (k, v) -> putInt(k, v) }
                putBoolean("show_outline", true)
            }.commit())
            val baseline = prefs.all
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                open(scenario)
                scenario.onActivity { a ->
                    a.checkEditor(custom, true)
                    a.click(R.id.beautySkinTab)
                    assertTrue(a.findViewById<View>(R.id.beautySkinControls).isShown)
                    a.click(R.id.beautyNatural)
                    a.click(R.id.beautyShapeTab)
                    assertTrue(a.findViewById<View>(R.id.beautyShapeControls).isShown)
                    a.click(R.id.beautyOutline)
                    a.checkEditor(natural, false)
                    assertEquals("preview wrote preferences", baseline, prefs.all)
                    a.click(R.id.beautyCancel)
                    assertFalse(a.findViewById<View>(R.id.beautyConfirm).isShown)
                    assertEquals("cancel changed preferences", baseline, prefs.all)
                }
                open(scenario)
                scenario.onActivity { a ->
                    a.checkEditor(custom, true)
                    a.click(R.id.beautyNatural)
                    a.click(R.id.beautyOutline)
                    a.click(R.id.beautyConfirm)
                    assertEquals(baseline + keys.zip(natural).toMap() + ("show_outline" to false), prefs.all)
                }
                scenario.recreate()
                open(scenario)
                scenario.onActivity { it.checkEditor(natural, false) }
            }
        } finally {
            assertTrue(prefs.edit().apply {
                keys.forEach { if (it in original) putInt(it, original[it] as Int) else remove(it) }
                if ("show_outline" in original) putBoolean("show_outline", original["show_outline"] as Boolean)
                else remove("show_outline")
            }.commit())
        }
    }
}
