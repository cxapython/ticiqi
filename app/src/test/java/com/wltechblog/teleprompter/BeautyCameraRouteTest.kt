// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import org.junit.Assert.assertEquals
import org.junit.Test

class BeautyCameraRouteTest {
    @Test fun backendPreferenceDoesNotAttachAnEffectWhenBeautyIsOff() {
        assertEquals(BeautyCameraRoute.DIRECT, route(BeautySettings(), preferM3 = true))
        assertEquals(BeautyCameraRoute.DIRECT, route(BeautySettings(), preferM3 = false))
    }

    @Test fun enteringAndLeavingEditorWithZeroSavedSettingsOnlyUsesGpuInEditor() {
        for (preferM3 in listOf(false, true)) {
            val saved = BeautySettings()
            assertEquals(BeautyCameraRoute.DIRECT, route(saved, preferM3 = preferM3))
            assertEquals(if (preferM3) BeautyCameraRoute.M3 else BeautyCameraRoute.GPU,
                route(saved, editing = true, preferM3 = preferM3))
            // Cancel keeps saved zero; confirming a nonzero selection keeps the same backend.
            assertEquals(BeautyCameraRoute.DIRECT, route(saved, preferM3 = preferM3))
            assertEquals(if (preferM3) BeautyCameraRoute.M3 else BeautyCameraRoute.GPU,
                route(BeautySettings.Natural, preferM3 = preferM3))
        }
    }

    @Test fun eachIndividualEffectKeepsItsBackendWithoutAnOpenEditor() {
        val effects = listOf(BeautySettings(skin = 1, brighten = 0), BeautySettings(brighten = 1),
            BeautySettings(ruddy = 1), BeautySettings(temperature = -1), BeautySettings(temperature = 1),
            BeautySettings(slim = 1), BeautySettings(eyes = 1), BeautySettings(nose = 1),
            BeautySettings(forehead = 1), BeautySettings(chin = -1), BeautySettings(jaw = 1))
        for (settings in effects) {
            assertEquals(settings.toString(), BeautyCameraRoute.M3, route(settings, preferM3 = true))
            assertEquals(settings.toString(), BeautyCameraRoute.GPU, route(settings, preferM3 = false))
        }
    }

    @Test fun failureFallbackIsDirectEvenWithEffectsAndEditor() {
        for (preferM3 in listOf(false, true)) {
            assertEquals(BeautyCameraRoute.DIRECT,
                route(BeautySettings.Natural, editing = true, allowBeauty = false, preferM3 = preferM3))
        }
    }

    @Test fun masterOffWinsOverSavedEffectsAndEditorForBothBackends() {
        for (preferM3 in listOf(false, true)) {
            for (editing in listOf(false, true)) {
                for (settings in listOf(BeautySettings(), BeautySettings.Natural)) {
                    assertEquals(BeautyCameraRoute.DIRECT,
                        route(settings, editing, beautyEnabled = false, preferM3 = preferM3))
                }
            }
        }
    }

    @Test fun turningMasterBackOnRestoresTheRouteWithoutZeroingLevels() {
        val saved = BeautySettings(skin = 60, brighten = 50)
        assertEquals(BeautyCameraRoute.DIRECT, route(saved, beautyEnabled = false, preferM3 = true))
        assertEquals(BeautyCameraRoute.M3, route(saved, beautyEnabled = true, preferM3 = true))
        assertEquals(BeautyCameraRoute.GPU, route(saved, beautyEnabled = true, preferM3 = false))
    }

    private fun route(settings: BeautySettings, editing: Boolean = false, beautyEnabled: Boolean = true,
                      allowBeauty: Boolean = true, preferM3: Boolean) =
        BeautyCameraRoute.select(settings, editing, beautyEnabled, allowBeauty, preferM3)
}
