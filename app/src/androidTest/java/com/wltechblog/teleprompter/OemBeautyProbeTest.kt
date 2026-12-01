package com.wltechblog.teleprompter

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OemBeautyProbeTest {
    @Test fun reportKeysVisibleToNormalApp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val manager = inst.targetContext.getSystemService(CameraManager::class.java)
        val text = manager.cameraIdList.joinToString("\n") { id ->
            val c = manager.getCameraCharacteristics(id)
            val keys = c.availableCaptureRequestKeys.orEmpty().map { it.name }
            val named = keys.filter { it.contains("beaut", true) || it.contains("retouch", true) }
            val chars = c.keys.map { it.name }.filter { it.contains("beaut", true) || it.contains("retouch", true) }
            val extensions = if (Build.VERSION.SDK_INT >= 31) manager.getCameraExtensionCharacteristics(id).supportedExtensions else emptyList()
            "camera=$id lens=${c.get(CameraCharacteristics.LENS_FACING)} requestCount=${keys.size} beautyRequestKeys=$named beautyCharacteristics=$chars extensions=$extensions retouch=${CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH in extensions}"
        }
        inst.sendStatus(2, android.os.Bundle().apply { putString("stream", "\n$text\n") })
    }
}
