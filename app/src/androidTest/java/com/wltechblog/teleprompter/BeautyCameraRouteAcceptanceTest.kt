// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.CompoundButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import org.hamcrest.Matchers.`is`
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.mtlab.MtRtPassthrough
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Run explicitly on a disposable AVD with -camera-back emulated -camera-front none -no-audio. */
class BeautyCameraRouteAcceptanceTest {
    @Test fun classicFineTuneCancelsOrPersistsAcrossRelaunch() {
        val prefs = syntheticCameraContext().getSharedPreferences("video_beauty", 0)
        check(prefs.all.isEmpty()) { "Use a fresh dedicated emulator installation" }
        try {
            // Legacy storage: brighten follows skin, no profile key.
            check(prefs.edit().putInt("level", 27).commit())
            val original = prefs.all
            var tuned = 0
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForStreaming(scenario)
                scenario.click(R.id.beautyButton)
                scenario.click(R.id.beautyClassic)
                scenario.click(R.id.beautyCancel)
                assertEquals(original, prefs.all)
                scenario.click(R.id.beautyButton)
                scenario.onActivity { activity ->
                    assertEquals(BeautySettings(skin = 27), (field("beautyPanel").get(activity) as BeautyPanel).selection())
                }
                scenario.click(R.id.beautyClassic)
                scenario.onActivity { activity ->
                    activity.findViewById<View>(R.id.beautySkinTab).performClick()
                    val panel = field("beautyPanel").get(activity) as BeautyPanel
                    assertEquals(BeautySettings.Classic, panel.selection())
                    val bar = activity.findViewById<SeekBar>(R.id.brightStrength)
                    val right = android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                    bar.onKeyDown(right, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, right))
                    tuned = bar.progress
                    assertTrue(tuned > 50)
                    assertEquals(BeautySettings.Classic.copy(brighten = tuned), panel.selection())
                }
                assertEquals(original, prefs.all)
                scenario.click(R.id.beautyConfirm)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForStreaming(scenario)
                val saved = BeautySettings.Classic.copy(brighten = tuned)
                scenario.onActivity { assertEquals(saved, field("beauty").get(it)) }
                scenario.click(R.id.beautyButton)
                scenario.click(R.id.beautyNatural)
                scenario.onActivity { assertEquals(BeautySettings.Natural, (field("beautyPanel").get(it) as BeautyPanel).selection()) }
                scenario.click(R.id.beautyCancel)
                scenario.click(R.id.beautyButton)
                scenario.onActivity { assertEquals(saved, (field("beautyPanel").get(it) as BeautyPanel).selection()) }
                scenario.click(R.id.beautyNatural)
                scenario.click(R.id.beautyConfirm)
                assertFalse(prefs.getBoolean("classic_whitening", false))
            }
        } finally { assertTrue(prefs.edit().clear().commit()) }
    }

    @Test fun legacyBackendPreferenceOnlyUsesM3ForEditingOrSavedEffects() {
        val app = syntheticCameraContext()
        val prefs = app.getSharedPreferences("video_beauty", 0)
        check(prefs.all.isEmpty()) { "Use a fresh emulator installation" }
        assertTrue(prefs.edit().putBoolean("mt_rt_passthrough", true).commit())
        MtRtPassthrough.reset()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForStreaming(scenario)
                SystemClock.sleep(400)
                assertEquals("saved zero attached RT", 0, MtRtPassthrough.framesRendered)
                scenario.click(R.id.beautyButton)
                await("zero-strength editor didn't start M3") { MtRtPassthrough.framesRendered > 5 }
                scenario.onActivity { activity ->
                    val engine = activity.findViewById<CompoundButton>(R.id.beautyMtEngine)
                    assertTrue(engine.isChecked)
                    engine.toggle()
                    assertFalse(engine.isChecked)
                }
                scenario.click(R.id.beautyCancel)
                val afterCancel = assertDirectStreaming(scenario)
                assertFalse("engine switch persisted on cancel", prefs.contains("mt_engine"))

                scenario.click(R.id.beautyButton)
                await("reopening editor didn't start M3") { MtRtPassthrough.framesRendered > afterCancel + 5 }
                scenario.click(R.id.beautyNatural)
                scenario.click(R.id.beautyConfirm)
                val afterConfirm = MtRtPassthrough.framesRendered
                waitForStreaming(scenario)
                await("confirmed effects didn't keep M3") { MtRtPassthrough.framesRendered > afterConfirm + 5 }
                assertEquals(BeautySettings.Natural.skin, prefs.getInt("level", 0))
                assertTrue(prefs.getBoolean("mt_engine", false))

                scenario.click(R.id.beautyButton)
                scenario.onActivity { activity ->
                    for (id in listOf(R.id.beautyStrength, R.id.brightStrength, R.id.slimStrength,
                        R.id.eyesStrength, R.id.noseStrength, R.id.jawStrength)) {
                        activity.findViewById<SeekBar>(id).progress = 0
                    }
                }
                scenario.click(R.id.beautyConfirm)
                assertDirectStreaming(scenario)
                assertEquals(0, prefs.getInt("level", -1))
            }
        } finally {
            assertTrue(prefs.edit().clear().commit())
        }
    }

    @Test fun masterSwitchIsImmediateAndTransactional() {
        val app = syntheticCameraContext()
        val prefs = app.getSharedPreferences("video_beauty", 0)
        check(prefs.all.isEmpty()) { "Use a fresh emulator installation" }
        assertTrue(prefs.edit().putInt("level", 60).putInt("brighten", 50)
            .putBoolean("mt_engine", false).putBoolean("mt_rt_passthrough", true).commit())
        val keepOff = InstrumentationRegistry.getArguments().getString("keepBeautyOffForColdStart") == "true"
        MtRtPassthrough.reset()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                // No master key: preserve the nonzero legacy route even with MT engine disabled.
                awaitM3(scenario, 0)
                scenario.assertMainBeautyState(true)
                scenario.click(R.id.beautyButton)
                scenario.assertEditorMaster(true)
                scenario.click(R.id.beautyMaster)
                scenario.assertEditorMaster(false)
                val offBeforeCancel = assertDirectStreaming(scenario)
                assertFalse(prefs.contains("beauty_enabled"))
                scenario.click(R.id.beautyCancel)
                awaitM3(scenario, offBeforeCancel)
                scenario.assertMainBeautyState(true)
                assertFalse(prefs.contains("beauty_enabled"))

                scenario.click(R.id.beautyButton)
                scenario.click(R.id.beautyMaster)
                scenario.assertEditorMaster(false)
                val offBeforeConfirm = assertDirectStreaming(scenario)
                scenario.click(R.id.beautyConfirm)
                assertEquals(offBeforeConfirm, assertDirectStreaming(scenario))
                scenario.assertMainBeautyState(false)
                assertTrue(prefs.contains("beauty_enabled"))
                assertFalse(prefs.getBoolean("beauty_enabled", true))
                assertEquals(60, prefs.getInt("level", 0))
                assertEquals(50, prefs.getInt("brighten", 0))
                assertFalse(prefs.getBoolean("mt_engine", true))
                assertTrue(prefs.getBoolean("mt_rt_passthrough", false))
            }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val offAfterReopen = assertDirectStreaming(scenario)
                scenario.assertMainBeautyState(false)
                scenario.click(R.id.beautyButton)
                scenario.assertEditorMaster(false)
                assertEquals(offAfterReopen, assertDirectStreaming(scenario))
                // The MT switch remains a separate draft and can never attach an effect while master is off.
                scenario.click(R.id.beautyMtEngine)
                assertEquals(offAfterReopen, assertDirectStreaming(scenario))
                scenario.click(R.id.beautyMaster)
                scenario.assertEditorMaster(true, engine = true)
                awaitM3(scenario, offAfterReopen)
                scenario.click(R.id.beautyCancel)
                val offAfterCancel = assertDirectStreaming(scenario)
                scenario.assertMainBeautyState(false)
                assertFalse(prefs.getBoolean("beauty_enabled", true))
                assertFalse(prefs.getBoolean("mt_engine", true))

                scenario.click(R.id.beautyButton)
                scenario.click(R.id.beautyMaster)
                scenario.assertEditorMaster(true)
                awaitM3(scenario, offAfterCancel)
                val frames = MtRtPassthrough.framesRendered
                scenario.click(R.id.beautyConfirm)
                awaitM3(scenario, frames)
                scenario.assertMainBeautyState(true)
                assertTrue(prefs.getBoolean("beauty_enabled", false))
                assertEquals(60, prefs.getInt("level", 0))
                assertEquals(50, prefs.getInt("brighten", 0))

                if (keepOff) {
                    scenario.click(R.id.beautyButton)
                    scenario.click(R.id.beautyMaster)
                    scenario.click(R.id.beautyConfirm)
                    scenario.assertMainBeautyState(false)
                    assertDirectStreaming(scenario)
                }
            }
        } finally {
            if (!keepOff) assertTrue(prefs.edit().clear().commit())
        }
    }

    @Test fun recordingAndPendingFinalizePreventBeautyRebind() {
        val app = syntheticCameraContext()
        val prefs = app.getSharedPreferences("video_beauty", 0)
        check(prefs.all.isEmpty()) { "Use a fresh emulator installation" }
        assertTrue(prefs.edit().putInt("level", 60).putBoolean("beauty_enabled", false)
            .putBoolean("mt_rt_passthrough", true).commit())
        val file = File.createTempFile("synthetic-route-recording-", ".mp4", app.cacheDir)
        val started = CountDownLatch(1)
        val finalized = CountDownLatch(1)
        var finalize: VideoRecordEvent.Finalize? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForStreaming(scenario)
                scenario.onActivity { activity ->
                    // Use the production VideoCapture with a generated camera, without .withAudioEnabled().
                    @Suppress("UNCHECKED_CAST")
                    val capture = field("videoCapture").get(activity) as VideoCapture<Recorder>
                    val recording = capture.output.prepareRecording(activity, FileOutputOptions.Builder(file).build())
                        .start(ContextCompat.getMainExecutor(activity)) { event ->
                            when (event) {
                                is VideoRecordEvent.Start -> started.countDown()
                                is VideoRecordEvent.Finalize -> {
                                    finalize = event
                                    invoke(activity, "onRecordingFinalized", arrayOf(VideoRecordEvent.Finalize::class.java,
                                        File::class.java), event, null)
                                    finalized.countDown()
                                }
                            }
                        }
                    field("activeRecording").set(activity, recording)
                    invoke(activity, "updateCameraControls")
                }
                assertTrue("synthetic recording didn't start", started.await(12, TimeUnit.SECONDS))
                SystemClock.sleep(800)
                scenario.onActivity { activity ->
                    val capture = field("videoCapture").get(activity)
                    fun assertLocked(phase: String) {
                        assertFalse(activity.findViewById<View>(R.id.beautyButton).isEnabled)
                        invoke(activity, "showBeautyOptions")
                        assertFalse(activity.findViewById<View>(R.id.beautyEditor).isShown)
                        invoke(activity, "bindCameraUseCases", arrayOf(ProcessCameraProvider::class.java,
                            Boolean::class.javaPrimitiveType!!), field("cameraProvider").get(activity), true)
                        assertSame("$phase re-bound the recorder", capture, field("videoCapture").get(activity))
                        Log.i("BeautyRouteTest", "$phase: editor hidden, VideoCapture unchanged")
                    }
                    assertLocked("Recording")
                    activity.findViewById<View>(R.id.recordButton).performClick()
                    assertEquals(true, field("stoppingRecording").get(activity))
                    assertLocked("Stop pending Finalize")
                }
                assertTrue("synthetic recording didn't finalize", finalized.await(12, TimeUnit.SECONDS))
                assertEquals(VideoRecordEvent.Finalize.ERROR_NONE, finalize!!.error)
                assertTrue(file.length() > 0)
                Log.i("BeautyRouteTest", "Finalize: error=${finalize!!.error}, synthetic bytes=${file.length()}")
                scenario.click(R.id.beautyButton)
                val beforeResume = MtRtPassthrough.framesRendered
                scenario.click(R.id.beautyMaster)
                awaitM3(scenario, beforeResume)
                scenario.click(R.id.beautyCancel)
                assertDirectStreaming(scenario)
            }
        } finally {
            file.delete()
            assertTrue(prefs.edit().clear().commit())
        }
    }

    /** Explicitly opted-in emulated HAL only. Never open a physical camera or request audio. */
    @Test fun layerMenuKeepsCameraBinding() {
        val app = syntheticCameraContext()
        val prefs = app.getSharedPreferences("video_beauty", 0)
        check(prefs.all.isEmpty()) { "Use a fresh emulator installation" }
        check(prefs.edit().putInt("level", 60).putInt("brighten", 50).putBoolean("mt_engine", true)
            .putBoolean("mt_rt_passthrough", true).commit())
        val report = StringBuilder("run\tmode\towner\tboundCapture\tinputSize\toutputSize\tfirstPts\tlastPts\tframes\tminLuma\tmaxLuma\n")
        try {
            MtRtPassthrough.reset()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitM3(scenario, 0)
                lateinit var owner: VideoBeautyProcessor
                lateinit var capture: VideoCapture<*>
                lateinit var preview: android.view.TextureView
                scenario.onActivity { a ->
                    owner = field("beautyProcessor").get(a) as VideoBeautyProcessor
                    capture = field("videoCapture").get(a) as VideoCapture<*>
                    preview = a.findViewById<PreviewView>(R.id.cameraPreview).getChildAt(0) as android.view.TextureView
                }
                fun choose(label: String) {
                    scenario.onActivity { a -> assertTrue(a.findViewById<View>(R.id.beautyButton).performLongClick()) }
                    onData(`is`(label)).inRoot(isDialog()).perform(click())
                }
                val ladder = listOf(LiveAb.Mode.RAW, LiveAb.Mode.SKIN_NO_AI, LiveAb.Mode.RT_NO_AI,
                    LiveAb.Mode.NO_AI, LiveAb.Mode.FACE_ONLY, LiveAb.Mode.SEG_ONLY, LiveAb.Mode.FULL, LiveAb.Mode.RECENT, LiveAb.Mode.MATCHED)
                var lastRun = -1
                for (mode in ladder + ladder.asReversed().drop(1)) {
                    choose(mode.label)
                    await("no fresh batch for $mode") {
                        val f = LiveAb.latest
                        f != null && f.mode == mode && !f.restore && f.run.id > lastRun &&
                            LiveAb.snapshot().count { it.valid && it.run === f.run && !it.restore } >= 8
                    }
                    val run = requireNotNull(LiveAb.latest).run
                    val rows = LiveAb.snapshot().filter { it.run === run }
                    assertSame(owner, run.owner.get()); lastRun = run.id
                    assertTrue(rows.all { !it.restore && it.valid && (it.rtTex > 0) == !mode.skipRt && it.lutApplied == !mode.skipLut })
                    assertTrue(rows.zipWithNext().all { (a,b) -> b.pts > a.pts })
                    scenario.onActivity { a ->
                        val v = a.findViewById<PreviewView>(R.id.cameraPreview)
                        assertEquals(PreviewView.StreamState.STREAMING, v.previewStreamState.value)
                        assertSame(preview, v.getChildAt(0)); assertSame(owner, field("beautyProcessor").get(a))
                        assertSame(capture, field("videoCapture").get(a))
                        assertTrue((field("cameraProvider").get(a) as ProcessCameraProvider).isBound(capture))
                        // Emulator's generated checkerboard, preview texture only; never write pixels.
                        val tiny = requireNotNull(preview.getBitmap(16,16))
                        try {
                            val luma = (0 until 256).map { val c=tiny.getPixel(it%16,it/16)
                                (android.graphics.Color.red(c)*3 + android.graphics.Color.green(c)*6 + android.graphics.Color.blue(c))/10 }
                            assertTrue("$mode black/flat preview: ${luma.min()}..${luma.max()}", luma.max()-luma.min()>12)
                            report.appendLine(listOf(run.id,mode,run.ownerId,System.identityHashCode(capture),rows.first().input,
                                rows.first().output,rows.first().pts,rows.last().pts,rows.size,luma.min(),luma.max()).joinToString("\t"))
                        } finally { tiny.recycle() }
                    }
                }
                choose("恢复默认（停止诊断）")
                await("restore did not produce default preview") { !LiveAb.blocks(owner) && LiveAb.latest?.restore == true }
                assertSame(owner, LiveAb.latest?.run?.owner?.get())
                assertEquals(LiveAb.Mode.FULL, LiveAb.latest?.mode)
            }
        } finally {
            File(app.cacheDir,"ladder-binding.tsv").writeText(report.toString()); prefs.edit().clear().commit()
        }
    }

    private fun syntheticCameraContext() = InstrumentationRegistry.getInstrumentation().targetContext.also { app ->
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticCamera") == "true" &&
            Build.HARDWARE == "ranchu")
        assertEquals(PackageManager.PERMISSION_GRANTED, app.checkSelfPermission(Manifest.permission.CAMERA))
        assertEquals(PackageManager.PERMISSION_DENIED, app.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
    }

    private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun invoke(activity: MainActivity, name: String, types: Array<Class<*>> = emptyArray(), vararg args: Any?) =
        MainActivity::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(activity, *args)

    private fun ActivityScenario<MainActivity>.assertEditorMaster(enabled: Boolean, engine: Boolean = false) =
        onActivity { activity ->
            assertEquals(enabled, activity.findViewById<CompoundButton>(R.id.beautyMaster).isChecked)
            assertEquals(engine, activity.findViewById<CompoundButton>(R.id.beautyMtEngine).isChecked)
            assertEquals(enabled, activity.findViewById<View>(R.id.beautyNatural).isEnabled)
            assertEquals(enabled, activity.findViewById<View>(R.id.beautyClassic).isEnabled)
            val skin = activity.findViewById<SeekBar>(R.id.beautyStrength)
            val bright = activity.findViewById<SeekBar>(R.id.brightStrength)
            assertEquals(enabled, skin.isEnabled)
            assertEquals(enabled, bright.isEnabled)
            assertEquals(60, skin.progress)
            assertEquals(50, bright.progress)
            if (!enabled) assertEquals(activity.getString(R.string.beauty_off_direct),
                activity.findViewById<TextView>(R.id.beautyFaceStatus).text.toString())
        }

    private fun ActivityScenario<MainActivity>.assertMainBeautyState(enabled: Boolean) = onActivity { activity ->
        val beautyButton = activity.findViewById<View>(R.id.beautyButton)
        assertEquals(enabled, beautyButton.isSelected)
        assertEquals(activity.getString(if (enabled) R.string.beauty_on else R.string.beauty_off),
            ViewCompat.getStateDescription(beautyButton).toString())
    }

    private fun awaitM3(scenario: ActivityScenario<MainActivity>, after: Int) {
        waitForStreaming(scenario)
        await("expected M3 to resume rendering") { MtRtPassthrough.framesRendered > after + 5 }
    }

    private fun ActivityScenario<MainActivity>.click(id: Int) = onActivity { activity ->
        val name = activity.resources.getResourceEntryName(id)
        val view = activity.findViewById<View>(id)
        assertTrue("$name not available", view.isShown && view.isEnabled && view.isClickable)
        if (view is CompoundButton) {
            val wasChecked = view.isChecked
            view.performClick() // CompoundButton toggles even when no regular click listener is registered.
            assertEquals(name, !wasChecked, view.isChecked)
        } else {
            assertTrue(name, view.performClick())
        }
    }

    private fun assertDirectStreaming(scenario: ActivityScenario<MainActivity>): Int {
        waitForStreaming(scenario)
        scenario.onActivity { activity ->
            assertSame(BeautyCameraRoute.DIRECT, field("boundBeautyRoute").get(activity))
            assertNull("direct preview has a processor", field("beautyProcessor").get(activity))
            val provider = field("cameraProvider").get(activity) as ProcessCameraProvider
            val capture = field("videoCapture").get(activity) as VideoCapture<*>
            assertTrue("direct route omitted video capture", provider.isBound(capture))
        }
        SystemClock.sleep(400) // Allow any frame already in flight to finish.
        val frames = MtRtPassthrough.framesRendered
        SystemClock.sleep(400)
        assertEquals("expected steady direct preview without RT draws", frames, MtRtPassthrough.framesRendered)
        return frames
    }

    private fun waitForStreaming(scenario: ActivityScenario<MainActivity>) = await("preview didn't stream") {
        var streaming = false
        scenario.onActivity { activity ->
            streaming = activity.findViewById<PreviewView>(R.id.cameraPreview).previewStreamState.value ==
                PreviewView.StreamState.STREAMING
        }
        streaming
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        throw AssertionError(message)
    }
}
