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
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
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
import androidx.appcompat.widget.TooltipCompat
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
    private val floatingPrefs by lazy { getSharedPreferences("floating_layout", MODE_PRIVATE) }
    private lateinit var floatingPrompt: FloatingPrompt
    private var previewGeometry: PreviewGeometry? = null
    private var previewAnchor: FloatPoint? = null
    private var previewWidthDp = 0f

    private data class PreviewGeometry(
        val home: FloatPoint, val bounds: DragRegion,
        val size: FloatPoint, val minWidth: Int, val maxWidth: Int
    ) {
        fun position(anchor: FloatPoint?): FloatPoint = anchor?.let(bounds::fromFraction) ?: home
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraLoading = false
    private var videoCapture: VideoCapture<Recorder>? = null
    private var lensFacing = CameraSelector.LENS_FACING_FRONT
    private var hasBothLenses = false
    private var activeRecording: Recording? = null
    private var stoppingRecording = false
    private var recordingSeconds = 0L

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
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.safeContent) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.safeContent)
        draft = LocalDraft(filesDir)
        floatingPrompt = FloatingPrompt(binding, floatingPrefs)
        previewWidthDp = floatingPrefs.getFloat("camera_width_dp", 0f)
        if (floatingPrefs.contains("camera_x")) {
            previewAnchor = FloatPoint(floatingPrefs.getFloat("camera_x", 0f), floatingPrefs.getFloat("camera_y", 0f))
        }
        scrollRate = ScrollRate(resources.displayMetrics.density)
        lensFacing = savedInstanceState?.getInt(STATE_LENS, lensFacing) ?: lensFacing
        speed = savedInstanceState?.getInt(STATE_SPEED, speed) ?: speed
        appliedDefaultSpeed = savedInstanceState?.getInt(STATE_DEFAULT_SPEED)?.takeIf { it > 0 }
        scrollStarted = savedInstanceState?.getBoolean(STATE_SCROLL_STARTED) ?: false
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
        ViewCompat.setAccessibilityHeading(captureTitle, true)
        promptCard.clipToOutline = true
        editButton.setOnClickListener { editor.launch(Intent(this@MainActivity, DraftEditorActivity::class.java)) }
        importButton.setOnClickListener { confirmImport { launchPicker() } }
        settingsButton.setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        recordButton.setOnClickListener { onRecordButtonPressed() }
        switchCameraButton.setOnClickListener { switchCamera() }
        playPauseButton.setOnClickListener { if (playing) pauseScroll() else startScroll() }
        resetButton.setOnClickListener { resetScroll() }
        listOf(editButton, importButton, switchCameraButton, settingsButton).forEach {
            TooltipCompat.setTooltipText(it, it.contentDescription)
        }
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
        cameraPreview.installFloatingDrag(getString(R.string.reset_camera_window), ::resetCameraWindow, ::startCameraDrag)
        cameraResizeHandle.installFloatingDrag(start = ::startCameraResize)
        root.viewTreeObserver.addOnGlobalLayoutListener { updatePreviewLayout() }
    }

    private fun applyPreferences() {
        val prefs = getSharedPreferences(SettingsActivity.PREFS_NAME, MODE_PRIVATE)
        val fontSize = prefs.getInt(SettingsActivity.KEY_FONT_SIZE, SettingsActivity.DEFAULT_FONT_SIZE)
        val opacity = prefs.getInt(SettingsActivity.KEY_OPACITY, SettingsActivity.DEFAULT_OPACITY)
        val defaultSpeed = prefs.getInt(SettingsActivity.KEY_DEFAULT_SPEED, SettingsActivity.DEFAULT_SPEED)
        binding.scriptText.textSize = fontSize.coerceIn(12, 72).toFloat()
        (binding.promptCard.background.mutate() as GradientDrawable).setColor(promptTint(opacity))
        if (appliedDefaultSpeed != defaultSpeed) {
            binding.scrollSpeed.progress = (defaultSpeed - 1).coerceIn(0, 99)
            appliedDefaultSpeed = defaultSpeed
        }
        val useSmallPreview = prefs.getBoolean(SettingsActivity.KEY_SMALL_PREVIEW, false)
        if (useSmallPreview != smallPreview) {
            smallPreview = useSmallPreview
            adaptLayout(resources.configuration)
        } else {
            updatePreviewLayout()
        }
    }

    private fun adaptLayout(configuration: Configuration) = with(binding) {
        val sideControls = !smallPreview && configuration.screenWidthDp >= 360 &&
            (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE || configuration.screenHeightDp < 340)
        val sideControlsWidth = dp((configuration.screenWidthDp * 0.42f).toInt().coerceIn(216, 280))
        body.orientation = if (sideControls) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        promptStage.layoutParams = if (sideControls) {
            LinearLayout.LayoutParams(0, -1, 1f)
        } else {
            LinearLayout.LayoutParams(-1, 0, 1f)
        }
        controls.layoutParams = LinearLayout.LayoutParams(if (sideControls) sideControlsWidth else -1, -2).apply {
            gravity = Gravity.BOTTOM
        }
        updatePreviewLayout()
    }

    private fun updatePreviewLayout() = with(binding) {
        val ready = videoCapture != null && granted(Manifest.permission.CAMERA)
        val pip = ready && smallPreview
        floatingPrompt.layout(smallPreview)
        captureTopShade.isVisible = !smallPreview
        captureBottomShade.isVisible = !smallPreview
        cameraPlaceholder.isVisible = !ready && !smallPreview
        val pipPlaced = placeSmallPreview(pip)
        if (!pip) placePreview(-1, -1, 0, 0)
        if (cameraPreview.clipToOutline != pip) {
            cameraPreview.setBackgroundResource(if (pip) R.drawable.bg_preview_pip else 0)
            cameraPreview.clipToOutline = pip
            cameraPreview.translationZ = if (pip) dp(6).toFloat() else 0f
            cameraPreview.contentDescription = getString(if (pip) R.string.move_camera_window else R.string.camera_preview)
        }
        if (!pipPlaced) {
            previewGeometry = null
            cameraPreview.translationX = 0f
            cameraPreview.translationY = 0f
        }
        cameraPreview.isVisible = ready && (!pip || pipPlaced)
        cameraResizeHandle.isVisible = pipPlaced
    }

    /** The preview floats only in the reading area. Controls always retain their full width. */
    private fun placeSmallPreview(pip: Boolean, resizeCorner: FloatPoint? = null): Boolean = with(binding) {
        if (!pip || body.orientation != LinearLayout.VERTICAL || promptStage.width <= 0 || promptStage.height <= 0) {
            return@with false
        }

        val stage = Rect(0, 0, promptStage.width, promptStage.height)
        root.offsetDescendantRectToMyCoords(promptStage, stage)
        stage.left += promptStage.paddingLeft
        stage.top += promptStage.paddingTop
        stage.right -= promptStage.paddingRight
        stage.bottom -= dp(4)

        val maxWidth = minOf(dp(176), stage.width(), previewWidthForHeight(stage.height()))
        if (maxWidth < dp(28)) return@with false
        val minWidth = minOf(dp(52), maxWidth)
        val width = (if (previewWidthDp > 0f) dp(previewWidthDp) else dp(88)).coerceIn(minWidth, maxWidth)
        val height = previewHeight(width)
        val bounds = DragRegion(stage.left.toFloat(), stage.top.toFloat(), (stage.right - width).toFloat(),
            (stage.bottom - height).toFloat())
        val rtl = root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val home = FloatPoint(if (rtl) bounds.left else bounds.right, bounds.bottom)
        val geometry = PreviewGeometry(home, bounds, FloatPoint(width.toFloat(), height.toFloat()), minWidth, maxWidth)
        previewGeometry = geometry
        if (resizeCorner != null) {
            val point = bounds.clamp(FloatPoint(resizeCorner.x - width, resizeCorner.y - height))
            previewAnchor = if (point == home) null else bounds.toFraction(point)
        }
        val baseX = home.x.roundToInt()
        val baseY = home.y.roundToInt()
        placePreview(width, height, baseY, if (rtl) baseX else root.width - baseX - width)
        positionResizeHandle(baseX, baseY, minOf(width, dp(36)))
        moveCameraWindow(geometry.position(previewAnchor), home)
        true
    }

    private fun positionResizeHandle(left: Int, top: Int, size: Int) = with(binding.cameraResizeHandle) {
        val params = layoutParams as FrameLayout.LayoutParams
        if (params.leftMargin != left || params.topMargin != top || params.width != size || params.height != size) {
            params.leftMargin = left
            params.topMargin = top
            params.width = size
            params.height = size
            layoutParams = params
        }
    }

    private fun moveCameraWindow(position: FloatPoint, home: FloatPoint) = with(binding) {
        val x = position.x - home.x
        val y = position.y - home.y
        cameraPreview.translationX = x
        cameraPreview.translationY = y
        cameraResizeHandle.translationX = x
        cameraResizeHandle.translationY = y
    }

    private fun startCameraResize(): ((FloatPoint, Boolean) -> Unit)? {
        val geometry = previewGeometry ?: return null
        val corner = geometry.position(previewAnchor) + geometry.size
        val density = resources.displayMetrics.density
        return { delta, finished ->
            previewGeometry?.let { current ->
                val width = resizedPreviewWidth(geometry.size.x, delta).roundToInt()
                    .coerceIn(current.minWidth, current.maxWidth)
                previewWidthDp = width / density
                placeSmallPreview(pip = true, resizeCorner = corner)
                if (finished) saveCameraLayout()
            }
        }
    }

    private fun startCameraDrag(): ((FloatPoint, Boolean) -> Unit)? {
        val geometry = previewGeometry ?: return null
        val origin = geometry.position(previewAnchor)
        return { delta, finished ->
            previewGeometry?.let { current ->
                val point = current.bounds.clamp(origin + delta)
                previewAnchor = if (point == current.home) null else current.bounds.toFraction(point)
                moveCameraWindow(point, current.home)
                if (finished) saveCameraLayout()
            }
        }
    }

    private fun resetCameraWindow(): Boolean {
        if (previewGeometry == null) return false
        previewAnchor = null
        previewWidthDp = 0f
        updatePreviewLayout()
        saveCameraLayout()
        return true
    }

    private fun saveCameraLayout() {
        val anchor = previewAnchor
        with(floatingPrefs.edit()) {
            if (anchor == null) remove("camera_x").remove("camera_y")
            else putFloat("camera_x", anchor.x).putFloat("camera_y", anchor.y)
            if (previewWidthDp > 0f) putFloat("camera_width_dp", previewWidthDp) else remove("camera_width_dp")
            apply()
        }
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

    private fun dp(value: Int) = dp(value.toFloat())

    private fun dp(value: Float) = (resources.displayMetrics.density * value).roundToInt()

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
        playPauseButton.setImageResource(if (playing) R.drawable.ic_prompt_pause else R.drawable.ic_prompt_play)
        playPauseButton.contentDescription = getString(when {
            playing -> R.string.pause
            scrollStarted -> R.string.resume_scroll
            else -> R.string.play
        })
        playLabel.setText(when {
            playing -> R.string.pause_short
            scrollStarted -> R.string.resume_short
            else -> R.string.play_short
        })
        playLabel.alpha = if (hasScript) 1f else 0.58f
        resetLabel.alpha = playLabel.alpha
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
        val status = getString(when {
            Manifest.permission.CAMERA in missing -> R.string.camera_off
            cameraLoading -> R.string.camera_loading_short
            videoCapture == null -> R.string.camera_unavailable_short
            Manifest.permission.RECORD_AUDIO in missing -> R.string.camera_mic_off
            Manifest.permission.WRITE_EXTERNAL_STORAGE in missing -> R.string.camera_storage_off
            lensFacing == CameraSelector.LENS_FACING_FRONT -> R.string.camera_front
            else -> R.string.camera_back
        })
        if (cameraStatus.text != status) cameraStatus.text = status
        val action = getString(when {
            stoppingRecording -> R.string.recording_finishing
            recording -> R.string.stop_recording
            Manifest.permission.CAMERA in missing -> R.string.enable_camera
            cameraLoading -> R.string.camera_loading
            missing.isNotEmpty() -> R.string.grant_recording
            videoCapture == null -> R.string.camera_retry
            else -> R.string.record
        })
        val label = if (recording && !stoppingRecording) getString(R.string.recording_indicator) else action
        if (recordLabel.text != label) recordLabel.text = label
        recordTime.isVisible = recording
        if (recording) recordTime.text = formatRecordingTime(recordingSeconds)
        recordButton.contentDescription = action
        // Give the shutter's action and the reason for a permission/retry state separate semantics.
        val hint = when {
            recording -> 0
            Manifest.permission.CAMERA in missing -> R.string.permission_camera
            cameraLoading -> 0
            videoCapture == null -> R.string.camera_unavailable
            Manifest.permission.RECORD_AUDIO in missing -> R.string.permission_audio
            Manifest.permission.WRITE_EXTERNAL_STORAGE in missing -> R.string.permission_storage
            else -> 0
        }
        ViewCompat.setStateDescription(recordButton, if (hint == 0) null else getString(hint))
        recordButton.setImageResource(if (recording) R.drawable.ic_shutter_stop else R.drawable.ic_shutter_record)
        recordButton.isEnabled = !stoppingRecording && !cameraLoading && !importing
        recordButton.alpha = if (recordButton.isEnabled) 1f else 0.52f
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
            recordingSeconds = 0
            activeRecording = pending.withAudioEnabled().start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Finalize -> onRecordingFinalized(event, legacyFile)
                    is VideoRecordEvent.Start, is VideoRecordEvent.Status -> showRecordedDuration(event)
                }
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

    private fun showRecordedDuration(event: VideoRecordEvent) {
        if (activeRecording == null || stoppingRecording || isDestroyed) return
        val seconds = event.recordingStats.recordedDurationNanos / 1_000_000_000L
        if (recordingSeconds != seconds) {
            recordingSeconds = seconds
            binding.recordTime.text = formatRecordingTime(seconds)
        }
    }

    private fun formatRecordingTime(seconds: Long) =
        getString(R.string.recording_time, seconds / 60, seconds % 60)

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
        private const val STATE_SCROLL_Y = "scroll_y"
        private const val STATE_SPEED = "speed"
        private const val STATE_DEFAULT_SPEED = "default_speed"
        private const val STATE_SCROLL_STARTED = "scroll_started"
        private const val STATE_LENS = "lens"
    }
}
