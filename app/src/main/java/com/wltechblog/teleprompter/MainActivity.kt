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

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import com.wltechblog.teleprompter.databinding.ActivityMainBinding
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var draft: LocalDraft
    private val importExecutor = Executors.newSingleThreadExecutor()
    private var importing = false
    private var script = ""

    private lateinit var scrollRate: ScrollRate
    private var playing = false
    private var scrollStarted = false
    private var touchingPrompt = false
    private var lastFrameMs = 0L
    private var speed = SettingsActivity.DEFAULT_SPEED
    private var appliedDefaultSpeed: Int? = null
    private var smallPreview = false
    private var sideControlsWidth = 0

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraLoading = false
    private var videoCapture: VideoCapture<Recorder>? = null
    private var lensFacing = CameraSelector.LENS_FACING_FRONT
    private var hasBothLenses = false
    private var activeRecording: Recording? = null
    private var stoppingRecording = false
    private lateinit var recordIdleTint: ColorStateList

    private val scrollFrame = object : Runnable {
        override fun run() {
            if (!playing) return
            val now = SystemClock.uptimeMillis()
            val elapsed = now - lastFrameMs
            lastFrameMs = now
            if (!touchingPrompt) {
                if (!binding.promptScroll.canScrollVertically(1)) {
                    pauseScroll()
                    return
                }
                val pixels = scrollRate.pixelsForFrame(speed, elapsed)
                if (pixels > 0) binding.promptScroll.scrollBy(0, pixels)
            }
            binding.promptScroll.postOnAnimation(this)
        }
    }

    private val permissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (granted(Manifest.permission.CAMERA)) startCamera()
        updateCameraControls()
        val missing = missingPermissions()
        if (missing.isNotEmpty() && missing.none(::shouldShowRequestPermissionRationale)) {
            AlertDialog.Builder(this)
                .setTitle(R.string.permission_settings_title)
                .setMessage(R.string.permission_settings_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.permission_settings_open) { _, _ -> openPermissionSettings() }
                .show()
        }
    }

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(::importScript)
    }

    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) restoreDraft(reset = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        draft = LocalDraft(filesDir)
        scrollRate = ScrollRate(resources.displayMetrics.density)
        lensFacing = savedInstanceState?.getInt(STATE_LENS, lensFacing) ?: lensFacing
        speed = savedInstanceState?.getInt(STATE_SPEED, speed) ?: speed
        appliedDefaultSpeed = savedInstanceState?.getInt(STATE_DEFAULT_SPEED)?.takeIf { it > 0 }
        scrollStarted = savedInstanceState?.getBoolean(STATE_SCROLL_STARTED) ?: false
        recordIdleTint = requireNotNull(binding.recordButton.backgroundTintList)
        setupControls()
        adaptLayout(resources.configuration)
        restoreDraft(reset = false)
        savedInstanceState?.let { state ->
            binding.promptScroll.post { binding.promptScroll.scrollTo(0, state.getInt(STATE_SCROLL_Y)) }
        } ?: handleExternalDocument(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleExternalDocument(intent)
    }

    override fun onResume() {
        super.onResume()
        applyPreferences()
        if (granted(Manifest.permission.CAMERA)) startCamera()
        updateCameraControls()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        adaptLayout(newConfig)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_SCROLL_Y, binding.promptScroll.scrollY)
        outState.putInt(STATE_SPEED, speed)
        outState.putInt(STATE_DEFAULT_SPEED, appliedDefaultSpeed ?: 0)
        outState.putInt(STATE_LENS, lensFacing)
        outState.putBoolean(STATE_SCROLL_STARTED, scrollStarted)
    }

    override fun onPause() {
        pauseScroll()
        super.onPause()
    }

    override fun onStop() {
        stopRecording()
        super.onStop()
    }

    override fun onDestroy() {
        importExecutor.shutdown()
        super.onDestroy()
    }

    private fun setupControls() = with(binding) {
        editButton.setOnClickListener { editor.launch(Intent(this@MainActivity, DraftEditorActivity::class.java)) }
        importButton.setOnClickListener { confirmImport { launchPicker() } }
        settingsButton.setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        recordButton.setOnClickListener { onRecordButtonPressed() }
        switchCameraButton.setOnClickListener { switchCamera() }
        playPauseButton.setOnClickListener { if (playing) pauseScroll() else startScroll() }
        resetButton.setOnClickListener { resetScroll() }
        scrollSpeed.isSaveEnabled = false
        scrollSpeed.bind(speed - 1) { progress, _ ->
            speed = progress + 1
            speedValue.text = getString(R.string.speed_current, speed)
            ViewCompat.setStateDescription(scrollSpeed, getString(R.string.speed_value, speed))
        }
        promptScroll.onDragInteraction = { touching ->
            touchingPrompt = touching
            if (!touching) scrollRate.reset()
        }
        promptStage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePreviewLayout() }
    }

    private fun applyPreferences() {
        val prefs = getSharedPreferences(SettingsActivity.PREFS_NAME, MODE_PRIVATE)
        val fontSize = prefs.getInt(SettingsActivity.KEY_FONT_SIZE, SettingsActivity.DEFAULT_FONT_SIZE)
        val opacity = prefs.getInt(SettingsActivity.KEY_OPACITY, SettingsActivity.DEFAULT_OPACITY)
        val defaultSpeed = prefs.getInt(SettingsActivity.KEY_DEFAULT_SPEED, SettingsActivity.DEFAULT_SPEED)
        binding.scriptText.textSize = fontSize.coerceIn(12, 72).toFloat()
        binding.promptScroll.setBackgroundColor(promptTint(opacity))
        if (appliedDefaultSpeed != defaultSpeed) {
            binding.scrollSpeed.progress = (defaultSpeed - 1).coerceIn(0, 99)
            appliedDefaultSpeed = defaultSpeed
        }
        smallPreview = prefs.getBoolean(SettingsActivity.KEY_SMALL_PREVIEW, false)
        WindowCompat.getInsetsController(window, binding.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (smallPreview) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
        }
        updatePreviewLayout()
    }

    private fun adaptLayout(configuration: Configuration) = with(binding) {
        val sideControls = configuration.screenWidthDp >= 360 &&
            (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE || configuration.screenHeightDp < 340)
        sideControlsWidth = if (sideControls) dp((configuration.screenWidthDp * 0.48f).toInt().coerceAtMost(236)) else 0
        body.orientation = if (sideControls) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        promptStage.layoutParams = if (sideControls) {
            LinearLayout.LayoutParams(0, -1, 1f)
        } else {
            LinearLayout.LayoutParams(-1, 0, 1f)
        }
        controls.layoutParams = if (sideControls) {
            LinearLayout.LayoutParams(sideControlsWidth, -1)
        } else {
            LinearLayout.LayoutParams(-1, -2)
        }
        promptControlsScroll.layoutParams = LinearLayout.LayoutParams(-1, -2)
        updatePreviewLayout()
    }

    private fun updatePreviewLayout() = with(binding) {
        val ready = videoCapture != null && granted(Manifest.permission.CAMERA)
        val inset = if (ready && smallPreview) dp(SMALL_PREVIEW_WIDTH_DP + 8) else 0
        val promptParams = promptScroll.layoutParams as LinearLayout.LayoutParams
        if (promptParams.marginEnd != inset) {
            promptParams.marginEnd = inset
            promptScroll.layoutParams = promptParams
        }
        cameraSpace.isVisible = ready && !smallPreview && body.orientation == LinearLayout.VERTICAL &&
            resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        if (ready && smallPreview) {
            val top = body.top + promptStage.top + promptStage.paddingTop
            val end = promptStage.paddingEnd + sideControlsWidth
            val height = (promptStage.height - promptStage.paddingTop - promptStage.paddingBottom)
                .coerceIn(1, dp(144))
            placePreview(dp(SMALL_PREVIEW_WIDTH_DP), height, top, end)
        } else {
            placePreview(-1, -1, 0, 0)
        }
        cameraPreview.visibility = if (ready) View.VISIBLE else View.INVISIBLE
    }

    private fun placePreview(width: Int, height: Int, top: Int, end: Int) {
        val params = binding.cameraPreview.layoutParams as FrameLayout.LayoutParams
        if (params.width == width && params.height == height && params.topMargin == top &&
            params.marginEnd == end) return
        params.width = width
        params.height = height
        params.gravity = Gravity.TOP or Gravity.END
        params.topMargin = top
        params.marginEnd = end
        binding.cameraPreview.layoutParams = params
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

    private fun restoreDraft(reset: Boolean) {
        try {
            script = draft.load()
            if (reset) resetScroll()
        } catch (error: IOException) {
            logAndToast(error, R.string.draft_load_error)
        }
        showScript()
    }

    private fun showScript() {
        binding.scriptText.text = if (script.isBlank()) getString(R.string.empty_draft) else script
        updateScrollControls()
    }

    private fun handleExternalDocument(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) {
            intent.data?.takeIf { it.scheme == "content" }?.let { uri ->
                confirmImport(R.string.draft_replace_file) { importScript(uri) }
            }
        }
    }

    private fun confirmImport(confirmText: Int = R.string.draft_replace, import: () -> Unit) {
        if (activeRecording != null || importing) {
            toast(R.string.draft_busy)
        } else if (script.isEmpty()) {
            import()
        } else {
            AlertDialog.Builder(this)
                .setTitle(R.string.draft_replace_title)
                .setMessage(R.string.draft_replace_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(confirmText) { _, _ -> import() }
                .show()
        }
    }

    private fun launchPicker() {
        try {
            filePicker.launch("text/plain")
        } catch (error: ActivityNotFoundException) {
            logAndToast(error, R.string.file_picker_missing)
        }
    }

    private fun importScript(uri: Uri) {
        if (importing || activeRecording != null) {
            toast(R.string.draft_busy)
            return
        }
        importing = true
        updateCameraControls()
        importExecutor.execute {
            var imported: String? = null
            var limitExceeded = false
            val message = try {
                val text = contentResolver.openInputStream(uri)?.use { ScriptText.read(it, stripBom = true) }
                    ?: throw IOException("No document stream")
                if (text.isBlank()) {
                    R.string.import_empty
                } else {
                    try {
                        draft.save(text)
                        imported = text
                        R.string.import_success
                    } catch (error: IOException) {
                        Log.w(TAG, "Draft write failed", error)
                        R.string.draft_save_error
                    }
                }
            } catch (_: ScriptText.TooLarge) {
                limitExceeded = true
                R.string.draft_too_large
            } catch (error: Exception) {
                Log.w(TAG, "Document import failed", error)
                R.string.import_error
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                importing = false
                imported?.let {
                    script = it
                    resetScroll()
                    showScript()
                }
                updateCameraControls()
                if (limitExceeded) {
                    toast(getString(message, ScriptText.MAX_KIB))
                } else {
                    toast(message)
                }
            }
        }
    }

    private fun updateScrollControls() = with(binding) {
        val hasScript = script.isNotBlank()
        playPauseButton.isEnabled = hasScript
        resetButton.isEnabled = hasScript
        scrollSpeed.isEnabled = hasScript
        playPauseButton.setText(when {
            playing -> R.string.pause
            scrollStarted -> R.string.resume_scroll
            else -> R.string.play
        })
    }

    private fun startScroll() {
        if (script.isBlank()) return
        if (!binding.promptScroll.canScrollVertically(1)) {
            toast(if (binding.promptScroll.scrollY > 0) R.string.scroll_at_end else R.string.scroll_not_needed)
            return
        }
        playing = true
        scrollStarted = true
        scrollRate.reset()
        lastFrameMs = SystemClock.uptimeMillis()
        updateScrollControls()
        binding.promptScroll.postOnAnimation(scrollFrame)
    }

    private fun pauseScroll() {
        playing = false
        binding.promptScroll.removeCallbacks(scrollFrame)
        updateScrollControls()
    }

    private fun resetScroll() {
        scrollStarted = false
        pauseScroll()
        binding.promptScroll.scrollTo(0, 0)
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun missingPermissions(): List<String> = buildList {
        if (!granted(Manifest.permission.CAMERA)) add(Manifest.permission.CAMERA)
        if (!granted(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            !granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        ) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun openPermissionSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } catch (error: ActivityNotFoundException) {
            logAndToast(error, R.string.permission_settings_error)
        }
    }

    private fun onRecordButtonPressed() {
        val missing = missingPermissions()
        when {
            activeRecording != null -> stopRecording()
            missing.isNotEmpty() -> permissionRequest.launch(missing.toTypedArray())
            videoCapture == null -> startCamera()
            else -> startRecording()
        }
    }

    private fun startCamera() {
        if (!granted(Manifest.permission.CAMERA) || cameraLoading || videoCapture != null) return
        cameraProvider?.let {
            bindCameraUseCases(it)
            return
        }
        cameraLoading = true
        updateCameraControls()
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (!isDestroyed) {
                cameraLoading = false
                try {
                    val provider = future.get()
                    cameraProvider = provider
                    bindCameraUseCases(provider)
                } catch (error: Exception) {
                    Log.w(TAG, "Camera initialization failed", error)
                    updateCameraControls()
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases(provider: ProcessCameraProvider) {
        videoCapture = null
        hasBothLenses = false
        try {
            val front = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
            val back = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
            if (front || back) {
                val selector = if (front && (lensFacing == CameraSelector.LENS_FACING_FRONT || !back)) {
                    lensFacing = CameraSelector.LENS_FACING_FRONT
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    lensFacing = CameraSelector.LENS_FACING_BACK
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                // Only this preview surface and CameraX's Recorder are bound; the prompt is UI only.
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
                }
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                    .build()
                val capture = VideoCapture.withOutput(recorder)
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, preview, capture)
                videoCapture = capture
                hasBothLenses = front && back
            }
        } catch (error: Exception) {
            Log.w(TAG, "Camera binding failed", error)
            provider.unbindAll()
        }
        updatePreviewLayout()
        updateCameraControls()
    }

    private fun switchCamera() {
        if (activeRecording != null || !hasBothLenses) return
        val provider = cameraProvider ?: return
        val previousLens = lensFacing
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
            CameraSelector.LENS_FACING_BACK
        } else {
            CameraSelector.LENS_FACING_FRONT
        }
        bindCameraUseCases(provider)
        if (videoCapture == null) {
            toast(R.string.camera_unavailable)
            lensFacing = previousLens
            bindCameraUseCases(provider)
        }
    }

    private fun updateCameraControls() = with(binding) {
        val recording = activeRecording != null
        val missing = missingPermissions()
        val status = when {
            recording -> if (stoppingRecording) 0 else R.string.recording_indicator
            Manifest.permission.CAMERA in missing -> R.string.permission_camera
            cameraLoading -> R.string.camera_loading
            videoCapture == null -> R.string.camera_unavailable
            Manifest.permission.RECORD_AUDIO in missing -> R.string.permission_audio
            Manifest.permission.WRITE_EXTERNAL_STORAGE in missing -> R.string.permission_storage
            else -> 0
        }
        cameraStatus.isVisible = status != 0
        if (status != 0) cameraStatus.setText(status)
        recordButton.setText(when {
            stoppingRecording -> R.string.recording_finishing
            recording -> R.string.stop_recording
            Manifest.permission.CAMERA in missing -> R.string.enable_camera
            cameraLoading -> R.string.camera_loading
            missing.isNotEmpty() -> R.string.grant_recording
            videoCapture == null -> R.string.camera_retry
            else -> R.string.record
        })
        recordButton.isEnabled = !stoppingRecording && !cameraLoading && !importing
        recordButton.backgroundTintList = if (recording && !stoppingRecording) {
            ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.recording_red))
        } else recordIdleTint
        switchCameraButton.isEnabled = !recording && videoCapture != null && hasBothLenses
        editButton.isEnabled = !recording && !importing
        importButton.isEnabled = !recording && !importing
        settingsButton.isEnabled = !recording
    }

    private fun startRecording() {
        val capture = videoCapture ?: return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            updateCameraControls()
            return
        }
        val timestamp = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss-SSS", Locale.US).format(Date())
        val name = "TeleprompterCN_$timestamp.mp4"
        val path = getString(R.string.recording_path)
        var legacyFile: File? = null
        try {
            binding.cameraPreview.display?.let { capture.targetRotation = it.rotation }
            val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, path)
                }
                val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                    .setContentValues(values).build()
                capture.output.prepareRecording(this, output)
            } else {
                val file = legacyRecordingFile(path, name)
                legacyFile = file
                capture.output.prepareRecording(this, FileOutputOptions.Builder(file).build())
            }
            activeRecording = pending.withAudioEnabled().start(ContextCompat.getMainExecutor(this)) { event ->
                if (event is VideoRecordEvent.Finalize) onRecordingFinalized(event, legacyFile)
            }
            updateCameraControls()
        } catch (error: SecurityException) {
            legacyFile?.delete()
            updateCameraControls()
            logAndToast(error, R.string.recording_error)
        } catch (error: Exception) {
            legacyFile?.delete()
            logAndToast(error, R.string.recording_error)
        }
    }

    @Suppress("DEPRECATION") // Only used on API 24–28, which have no RELATIVE_PATH in MediaStore.
    private fun legacyRecordingFile(path: String, name: String): File {
        val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        val directory = File(movies, path.substringAfter('/'))
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create video output directory")
        }
        return File(directory, name)
    }

    private fun stopRecording() {
        val recording = activeRecording ?: return
        if (stoppingRecording) return
        stoppingRecording = true
        recording.stop()
        updateCameraControls()
    }

    private fun onRecordingFinalized(event: VideoRecordEvent.Finalize, legacyFile: File?) {
        // If the app left the foreground CameraX can finalize a playable file as SOURCE_INACTIVE.
        val saved = !event.hasError() || (event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE &&
            (event.outputResults.outputUri != Uri.EMPTY || legacyFile?.let { it.length() > 0 } == true))
        if (legacyFile != null) {
            if (saved) {
                MediaScannerConnection.scanFile(applicationContext, arrayOf(legacyFile.absolutePath), arrayOf("video/mp4"), null)
            } else legacyFile.delete()
        }
        activeRecording = null
        stoppingRecording = false
        if (!isDestroyed) {
            updateCameraControls()
            if (saved) toast(R.string.recording_saved) else toast(getString(R.string.recording_error_code, event.error))
        }
    }

    private fun logAndToast(error: Exception, message: Int) {
        Log.w(TAG, "Operation failed", error)
        toast(message)
    }

    private fun toast(message: Int) = toast(getString(message))
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        private const val TAG = "TeleprompterCN"
        private const val SMALL_PREVIEW_WIDTH_DP = 104
        private const val STATE_SCROLL_Y = "scroll_y"
        private const val STATE_SPEED = "speed"
        private const val STATE_DEFAULT_SPEED = "default_speed"
        private const val STATE_SCROLL_STARTED = "scroll_started"
        private const val STATE_LENS = "lens"
    }
}
