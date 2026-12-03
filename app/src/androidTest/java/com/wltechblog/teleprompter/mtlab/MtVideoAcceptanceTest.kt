package com.wltechblog.teleprompter.mtlab

import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.platform.app.InstrumentationRegistry
import com.wltechblog.teleprompter.MainActivity
import com.wltechblog.teleprompter.R
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * M2b-2 acceptance: launches MainActivity on RMX3350 with the MT realtime engine
 * enabled (skin=30, brighten=22, mt_engine=true), records 10 seconds through the
 * CameraX preview+record path, then verifies the produced MP4. Render fps and MT
 * mask fps come from the "MtRt" logcat lines streamed by the host during the run.
 */
class MtVideoAcceptanceTest {
    companion object {
        const val TAG = "MtVideoAccept"
        const val RECORD_MS = 10_000L
    }

    @Test fun mtRealtimeRecord10s() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        // Grant runtime permissions idempotently; the record path needs both.
        for (perm in listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO")) {
            inst.uiAutomation.executeShellCommand("pm grant ${app.packageName} $perm").close()
        }
        // Seed beauty settings before MainActivity reads them in onCreate.
        app.getSharedPreferences("video_beauty", 0).edit()
            .putInt("level", 30).putInt("brighten", 22)
            .putInt("slim", 0).putInt("eyes", 0).putInt("forehead", 0)
            .putInt("nose", 0).putInt("chin", 0).putInt("jaw", 0)
            .putBoolean("mt_engine", true)
            .apply()
        Log.i(TAG, "prefs.seeded skin=30 brighten=22 mt_engine=true")

        val startWallMs = System.currentTimeMillis()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            // Camera bind + beauty effect init + MT engine model load take a few seconds.
            Thread.sleep(6_000)
            onView(withId(R.id.recordButton)).perform(click())
            Log.i(TAG, "recording.start")
            Thread.sleep(RECORD_MS)
            onView(withId(R.id.recordButton)).perform(click())
            Log.i(TAG, "recording.stop requested; waiting for finalize")
            // Finalize (MediaStore publish) can lag the stop by a few seconds.
            var videoUri: android.net.Uri? = null
            val deadline = System.currentTimeMillis() + 20_000
            while (videoUri == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(500)
                videoUri = newestRecording(app, startWallMs)
            }
            requireNotNull(videoUri) { "no finalized TeleprompterCN recording found" }

            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(app, videoUri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: -1L
            val size = app.contentResolver.openFileDescriptor(videoUri, "r")?.use { it.statSize } ?: -1L
            retriever.release()
            val line = String.format(
                Locale.US,
                "M2b-2 acceptance uri=%s duration=%dms size=%d bytes",
                videoUri, durationMs, size,
            )
            Log.i(TAG, line)
            assertTrue("duration ${durationMs}ms not in [8s, 15s]", durationMs in 8_000..15_000)
            assertTrue("recording too small: $size", size > 100_000)
            val dir = File(app.getExternalFilesDir(null), "mtlab-m2b")
            dir.mkdirs()
            File(dir, "m2b2-acceptance.txt").writeText(line + "\n")
            Log.i(TAG, "report.saved ${dir.absolutePath}/m2b2-acceptance.txt")
        } finally {
            scenario.close()
        }
    }

    private fun newestRecording(context: android.content.Context, sinceWallMs: Long): android.net.Uri? {
        val projection = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED)
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection,
            "${MediaStore.Video.Media.DISPLAY_NAME} LIKE 'TeleprompterCN_%' AND " +
                "${MediaStore.Video.Media.DATE_ADDED} >= ?",
            arrayOf((sinceWallMs / 1000L - 5L).toString()),
            "${MediaStore.Video.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            while (cursor.moveToNext()) {
                return android.content.ContentUris.withAppendedId(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(id))
            }
        }
        return null
    }
}
