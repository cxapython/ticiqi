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
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.TooltipCompat
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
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
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
    private lateinit var beautyPanel: BeautyPanel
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
    private val beautyPrefs by lazy { getSharedPreferences("video_beauty", MODE_PRIVATE) }
    private var beauty = BeautySettings()
    private var beautyEnabled = true
    private var boundBeautyRoute: BeautyCameraRoute? = null
    private var beautyProcessor: VideoBeautyProcessor? = null
    private var beautyFailedWhileRecording = false
    private var beautyReady = false
    private var beautyEditing = false
    private var mtEngineEnabled = true
    private var preferM3Beauty = false
    private val beautyBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeBeautyOptions(apply = false)
    }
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

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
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
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.safeContent.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            binding.beautyEditor.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
        binding.beautyFaceOutline.preview = binding.cameraPreview
        onBackPressedDispatcher.addCallback(this, beautyBack)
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
        fun savedStrength(key: String, default: Int = VideoBeauty.OFF) =
            beautyPrefs.getInt(key, default).coerceIn(VideoBeauty.OFF, VideoBeauty.MAX)
        val savedSkin = savedStrength(KEY_VIDEO_BEAUTY)
        beauty = BeautySettings(
            classicWhitening = beautyPrefs.getBoolean(KEY_CLASSIC_WHITENING, false),
            skin = savedSkin, slim = savedStrength(KEY_SLIM), eyes = savedStrength(KEY_EYES),
            forehead = savedStrength(KEY_FOREHEAD), brighten = savedStrength(KEY_BRIGHTEN, savedSkin),
            nose = savedStrength(KEY_NOSE), jaw = savedStrength(KEY_JAW),
            chin = beautyPrefs.getInt(KEY_CHIN, 0).coerceIn(-VideoBeauty.MAX, VideoBeauty.MAX),
            ruddy = savedStrength(KEY_RUDDY),
            temperature = beautyPrefs.getInt(KEY_TEMPERATURE, 0).coerceIn(-VideoBeauty.MAX, VideoBeauty.MAX),
        )
        // A missing switch preserves the legacy routing: saved levels apply, zero is direct outside the editor.
        beautyEnabled = beautyPrefs.getBoolean(KEY_BEAUTY_ENABLED, true)
        mtEngineEnabled = beautyPrefs.getBoolean(KEY_MT_ENGINE, true)
        preferM3Beauty = beautyPrefs.getBoolean(KEY_MT_RT_BACKEND, false)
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
        if (PreviewPair.ENABLED) PreviewPair.cancel()
        pauseScroll()
        super.onPause()
    }

    override fun onStop() {
        stopRecording()
        super.onStop()
    }

    override fun onDestroy() {
        importExecutor.shutdown()
        beautyProcessor?.close()
        beautyProcessor = null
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
        beautyButton.setOnClickListener { showBeautyOptions() }
        if (PreviewPair.ENABLED) PreviewPair.install(beautyButton) {
            beautyProcessor?.takeIf { it.isM3Preview && beautyReady && !cameraBindingLocked }
        }
        beautyPanel = BeautyPanel(beautyControls, ::previewBeautySettings)
        with(beautyControls) {
            beautyTabs.addOnButtonCheckedListener { _, id, checked ->
                if (checked) {
                    val skinTab = id == R.id.beautySkinTab
                    beautySkinControls.isVisible = skinTab
                    beautyShapeControls.isVisible = !skinTab
                    beautyControlScroll.scrollTo(0, 0)
                }
            }
            beautyClassic.setOnClickListener {
                beautyPanel.display(BeautySettings.Classic)
                previewBeautySettings()
                beautyClassic.announceForAccessibility(getString(R.string.beauty_classic_preview))
            }
            beautyNatural.setOnClickListener {
                beautyPanel.display(BeautySettings.Natural)
                previewBeautySettings()
                beautyNatural.announceForAccessibility(getString(R.string.beauty_natural_preview))
            }
        }
        beautyControls.beautyCancel.setOnClickListener { closeBeautyOptions(apply = false) }
        beautyControls.beautyConfirm.setOnClickListener { closeBeautyOptions(apply = true) }
        playPauseButton.setOnClickListener { if (playing) pauseScroll() else startScroll() }
        resetButton.setOnClickListener { resetScroll() }
        listOf(editButton, importButton, beautyButton, switchCameraButton, settingsButton).forEach {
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
        if (beautyEditing) {
            layoutBeautyPreview(ready)
            return@with
        }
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

    private fun layoutBeautyPreview(ready: Boolean) = with(binding) {
        captureTopShade.isVisible = false
        captureBottomShade.isVisible = false
        cameraPlaceholder.isVisible = false
        cameraResizeHandle.isVisible = false
        previewGeometry = null
        cameraPreview.translationX = 0f
        cameraPreview.translationY = 0f
        cameraPreview.translationZ = 0f
        if (cameraPreview.clipToOutline) {
            cameraPreview.clipToOutline = false
            cameraPreview.background = null
        }
        cameraPreview.contentDescription = getString(R.string.camera_preview)
        val sideBySide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val usableWidth = (root.width - beautyEditor.paddingLeft - beautyEditor.paddingRight).coerceAtLeast(0)
        val usableHeight = (root.height - beautyEditor.paddingTop - beautyEditor.paddingBottom).coerceAtLeast(0)
        val paneWidth = if (sideBySide) minOf((usableWidth * 0.46f).roundToInt(), dp(400)) else -1
        val paneHeight = if (sideBySide) -1 else minOf((usableHeight * 0.54f).roundToInt(), dp(336))
        val pane = beautyControls.root.layoutParams
        if (pane.width != paneWidth || pane.height != paneHeight || beautyEditor.orientation != orientation) {
            beautyEditor.orientation = orientation
            beautyPreviewSpace.layoutParams = if (sideBySide) LinearLayout.LayoutParams(0, -1, 1f)
                else LinearLayout.LayoutParams(-1, 0, 1f)
            beautyControls.root.layoutParams = LinearLayout.LayoutParams(paneWidth, paneHeight)
        }
        val space = beautyPreviewSpace
        if (space.isLaidOut && space.width > 0 && space.height > 0) {
            val end = if (beautyEditor.layoutDirection == View.LAYOUT_DIRECTION_RTL) space.left else root.width - space.right
            placePreview(space.width, space.height, space.top, end)
            cameraPreview.isVisible = ready
        } else {
            cameraPreview.isVisible = false
        }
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
            filePicker.launch(ScriptDocument.pickerMimeTypes)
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
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst() && it.columnCount > 0) it.getString(0) else null }
                    ?: uri.lastPathSegment
                val mime = contentResolver.getType(uri)
                val stream = contentResolver.openInputStream(uri) ?: throw IOException("No document stream")
                val text = stream.use { ScriptDocument.read(this, it, name, mime) }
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
            } catch (_: ScriptDocument.Unsupported) {
                R.string.import_unsupported
            } catch (_: ScriptDocument.SourceTooLarge) {
                R.string.import_file_too_large
            } catch (_: ScriptDocument.TooManyPages) {
                R.string.import_pdf_too_many_pages
            } catch (_: ScriptDocument.PdfWithoutText) {
                R.string.import_pdf_no_text
            } catch (_: ScriptDocument.ProtectedDocument) {
                R.string.import_protected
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
                } else if (message == R.string.import_pdf_too_many_pages) {
                    toast(getString(message, ScriptDocument.MAX_PDF_PAGES))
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
        if (beautyEditing) return
        val missing = missingPermissions()
        when {
            activeRecording != null -> stopRecording()
            missing.isNotEmpty() -> permissionRequest.launch(missing.toTypedArray())
            videoCapture == null -> startCamera()
            beautyProcessor != null && !beautyReady -> Unit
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

    private val cameraBindingLocked get() = activeRecording != null || stoppingRecording

    private val requestedBeautyEnabled get() =
        if (beautyEditing) binding.beautyControls.beautyMaster.isChecked else beautyEnabled

    private fun beautyCameraRoute(allowBeauty: Boolean = true) =
        BeautyCameraRoute.select(beauty, beautyEditing, requestedBeautyEnabled, allowBeauty, preferM3Beauty)

    private fun syncBeautyCameraRoute() {
        if (cameraBindingLocked) return
        if (boundBeautyRoute != beautyCameraRoute()) cameraProvider?.let { bindCameraUseCases(it) }
    }

    private fun bindCameraUseCases(provider: ProcessCameraProvider, allowBeauty: Boolean = true) {
        // Keep both use cases bound until Finalize, including while stop is pending.
        if (cameraBindingLocked) return
        val route = beautyCameraRoute(allowBeauty)
        boundBeautyRoute = null
        val previousProcessor = beautyProcessor
        beautyProcessor = null
        beautyReady = false
        videoCapture = null
        hasBothLenses = false
        try {
            try {
                provider.unbindAll()
            } finally {
                previousProcessor?.close()
            }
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
                // The prompt and controls are always UI only; the effect receives camera frames.
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
                }
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                    .build()
                val capture = VideoCapture.withOutput(recorder)
                if (route == BeautyCameraRoute.DIRECT) {
                    provider.bindToLifecycle(this, selector, preview, capture)
                } else {
                    val controls = binding.beautyControls
                    val settings = if (beautyEditing) beautyPanel.selection() else beauty
                    val mtEnabled = if (beautyEditing) controls.beautyMtEngine.isChecked else mtEngineEnabled
                    val processor = VideoBeautyProcessor(this, settings, mtEnabled = mtEnabled,
                        onReady = ::onBeautyReady, onError = ::onBeautyError,
                        onTrackingError = ::onTrackingError, onMtError = ::onMtError,
                        onFaceStatus = ::onBeautyFaceStatus, onFaceOutline = ::onBeautyFaceOutline,
                        mtRtPassthrough = route == BeautyCameraRoute.M3)
                    beautyProcessor = processor
                    if (beautyEditing) previewBeautySettings()
                    val group = UseCaseGroup.Builder()
                        .addUseCase(preview)
                        .addUseCase(capture)
                        .addEffect(processor.effect)
                        .build()
                    provider.bindToLifecycle(this, selector, group)
                }
                videoCapture = capture
                boundBeautyRoute = route
                Log.d(TAG, "Camera preview bound: route=$route")
                hasBothLenses = front && back
            }
        } catch (error: Exception) {
            Log.w(TAG, "Camera binding failed", error)
            if (route != BeautyCameraRoute.DIRECT) {
                if (beautyEditing) setBeautyEditorVisible(false)
                bindCameraUseCases(provider, allowBeauty = false)
                toast(R.string.beauty_unavailable)
                return
            }
            provider.unbindAll()
        }
        updatePreviewLayout()
        updateCameraControls()
    }

    private fun showBeautyOptions() = with(binding.beautyControls) {
        if (beautyEditing || cameraBindingLocked || cameraLoading || importing || videoCapture == null) return@with
        pauseScroll()
        beautyMaster.setOnCheckedChangeListener(null)
        beautyMaster.isChecked = beautyEnabled
        beautyMaster.setOnCheckedChangeListener { _, checked ->
            if (!beautyEditing || cameraBindingLocked) return@setOnCheckedChangeListener
            updateBeautyEditorMaster(checked)
            syncBeautyCameraRoute()
            previewBeautySettings()
        }
        beautyOutline.setOnCheckedChangeListener(null)
        beautyOutline.isChecked = beautyPrefs.getBoolean(KEY_SHOW_OUTLINE, true)
        beautyMtEngine.setOnCheckedChangeListener(null)
        beautyMtEngine.isChecked = mtEngineEnabled
        beautyMtEngine.setOnCheckedChangeListener { _, checked ->
            beautyProcessor?.setMtEnabled(checked)
            previewBeautySettings()
        }
        val skinTab = beautyTabs.checkedButtonId == R.id.beautySkinTab
        beautySkinControls.isVisible = skinTab
        beautyShapeControls.isVisible = !skinTab
        beautyControlScroll.scrollTo(0, 0)
        beautyPanel.display(beauty)
        beautyOutline.setOnCheckedChangeListener { _, checked ->
            if (!checked) binding.beautyFaceOutline.setContour(null)
            previewBeautySettings()
        }
        updateBeautyEditorMaster(beautyMaster.isChecked)
        setBeautyEditorVisible(true)
        syncBeautyCameraRoute()
        previewBeautySettings()
    }

    private fun updateBeautyEditorMaster(enabled: Boolean) = with(binding.beautyControls) {
        beautyPanel.setEnabled(enabled)
        beautyClassic.isEnabled = enabled
        beautyNatural.isEnabled = enabled
        beautyOutline.isEnabled = enabled
        if (enabled) showBeautyFaceStatus(VideoBeautyProcessor.FaceStatus.SEARCHING)
        else {
            binding.beautyFaceOutline.setContour(null)
            beautyFaceStatus.setText(R.string.beauty_off_direct)
            beautyFaceStatus.setTextColor(ContextCompat.getColor(root.context, R.color.on_dark_secondary))
        }
    }

    private fun previewBeautySettings() {
        if (!beautyEditing || !requestedBeautyEnabled || cameraBindingLocked) return
        beautyProcessor?.updateSettings(beautyPanel.selection(), editing = true,
            showOutline = binding.beautyControls.beautyOutline.isChecked)
    }

    private fun setBeautyEditorVisible(visible: Boolean) = with(binding) {
        beautyEditing = visible
        beautyBack.isEnabled = visible
        beautyEditor.isVisible = visible
        if (!visible) beautyFaceOutline.setContour(null)
        safeContent.isVisible = !visible
        cameraPreview.scaleType = if (visible) PreviewView.ScaleType.FIT_CENTER else PreviewView.ScaleType.FILL_CENTER
        updatePreviewLayout()
        updateCameraControls()
    }

    private fun closeBeautyOptions(apply: Boolean) {
        if (!beautyEditing || cameraBindingLocked) return
        val controls = binding.beautyControls
        if (apply) {
            saveBeautySettings(beautyPanel.selection(), controls.beautyMaster.isChecked,
                controls.beautyOutline.isChecked, controls.beautyMtEngine.isChecked)
        } else if (controls.beautyMtEngine.isChecked != mtEngineEnabled) {
            beautyProcessor?.setMtEnabled(mtEngineEnabled)
        }
        beautyProcessor?.updateSettings(beauty)
        setBeautyEditorVisible(false)
        syncBeautyCameraRoute()
    }

    private fun onBeautyFaceStatus(processor: VideoBeautyProcessor, status: VideoBeautyProcessor.FaceStatus) = runOnUiThread {
        if (!isDestroyed && beautyEditing && requestedBeautyEnabled && beautyProcessor === processor) showBeautyFaceStatus(status)
    }

    private fun onBeautyFaceOutline(processor: VideoBeautyProcessor, points: FloatArray?) = runOnUiThread {
        if (!isDestroyed && beautyEditing && requestedBeautyEnabled && beautyProcessor === processor && binding.beautyControls.beautyOutline.isChecked) {
            binding.beautyFaceOutline.setContour(points)
        }
    }

    private fun showBeautyFaceStatus(status: VideoBeautyProcessor.FaceStatus) = with(binding.beautyControls.beautyFaceStatus) {
        val found = status == VideoBeautyProcessor.FaceStatus.FOUND
        val ambiguous = status == VideoBeautyProcessor.FaceStatus.LANDMARKS_UNSTABLE
        if (!found && !ambiguous) binding.beautyFaceOutline.setContour(null)
        setText(when (status) {
            VideoBeautyProcessor.FaceStatus.SEARCHING -> R.string.beauty_face_searching
            VideoBeautyProcessor.FaceStatus.FOUND -> R.string.beauty_face_found
            VideoBeautyProcessor.FaceStatus.LANDMARKS_UNSTABLE -> R.string.beauty_face_unstable
            VideoBeautyProcessor.FaceStatus.MISSING -> R.string.beauty_face_missing
            VideoBeautyProcessor.FaceStatus.UNAVAILABLE -> R.string.beauty_face_unavailable
        })
        setTextColor(ContextCompat.getColor(context, if (found) R.color.accent else R.color.on_dark_secondary))
    }

    private fun saveBeautySettings(settings: BeautySettings, enabled: Boolean, showOutline: Boolean, mtEngine: Boolean) {
        beauty = settings
        beautyEnabled = enabled
        mtEngineEnabled = mtEngine
        val edit = beautyPrefs.edit().putInt(KEY_VIDEO_BEAUTY, settings.skin).putInt(KEY_SLIM, settings.slim)
            .putInt(KEY_EYES, settings.eyes).putInt(KEY_FOREHEAD, settings.forehead)
            .putInt(KEY_BRIGHTEN, settings.brighten).putInt(KEY_NOSE, settings.nose)
            .putInt(KEY_CHIN, settings.chin).putInt(KEY_JAW, settings.jaw)
            .putInt(KEY_RUDDY, settings.ruddy).putInt(KEY_TEMPERATURE, settings.temperature)
        if (settings.classicWhitening) edit.putBoolean(KEY_CLASSIC_WHITENING, true)
        else edit.remove(KEY_CLASSIC_WHITENING)
        edit.putBoolean(KEY_BEAUTY_ENABLED, enabled).putBoolean(KEY_SHOW_OUTLINE, showOutline)
            .putBoolean(KEY_MT_ENGINE, mtEngine).apply()
    }

    private fun onMtError(processor: VideoBeautyProcessor, error: Throwable) = runOnUiThread {
        if (isDestroyed || beautyProcessor !== processor) return@runOnUiThread
        Log.w(TAG, "MT engine disabled for this camera session; base smoothing remains", error)
        processor.setMtEnabled(false)
        toast(R.string.beauty_mt_error)
    }

    private fun onTrackingError(processor: VideoBeautyProcessor, error: Throwable) = runOnUiThread {
        if (isDestroyed || beautyProcessor !== processor) return@runOnUiThread
        Log.w(TAG, "Face tracking disabled for this camera session", error)
        toast(R.string.beauty_tracking_error)
    }

    private fun onBeautyReady(processor: VideoBeautyProcessor) = runOnUiThread {
        if (isDestroyed || beautyProcessor !== processor) return@runOnUiThread
        beautyReady = true
        updateCameraControls()
    }

    private fun onBeautyError(processor: VideoBeautyProcessor, error: Throwable) = runOnUiThread {
        if (isDestroyed || beautyProcessor !== processor) return@runOnUiThread
        Log.w(TAG, "Video beauty processing failed", error)
        if (beautyEditing) setBeautyEditorVisible(false)
        // A transient GPU/camera failure changes this capture session, not the user's preset.
        if (activeRecording != null) {
            beautyFailedWhileRecording = true
            stopRecording()
            toast(R.string.beauty_recording_error)
        } else {
            cameraProvider?.let { bindCameraUseCases(it, allowBeauty = false) }
            toast(R.string.beauty_unavailable)
        }
    }

    private fun switchCamera() {
        if (cameraBindingLocked || !hasBothLenses) return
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
        val recording = cameraBindingLocked
        val beautyLoading = beautyProcessor != null && !beautyReady
        val settings = if (beautyEditing) beautyPanel.selection() else beauty
        val beautyActive = requestedBeautyEnabled && beautyProcessor != null && settings.enabled && !beautyFailedWhileRecording
        beautyButton.isSelected = beautyActive
        beautyButton.isEnabled = !recording && !cameraLoading && !importing && videoCapture != null
        ViewCompat.setStateDescription(beautyButton, getString(if (beautyActive) R.string.beauty_on else R.string.beauty_off))
        val missing = missingPermissions()
        val status = getString(when {
            Manifest.permission.CAMERA in missing -> R.string.camera_off
            cameraLoading -> R.string.camera_loading_short
            beautyLoading -> R.string.beauty_loading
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
            beautyLoading -> R.string.beauty_loading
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
            cameraLoading || beautyLoading -> 0
            videoCapture == null -> R.string.camera_unavailable
            Manifest.permission.RECORD_AUDIO in missing -> R.string.permission_audio
            Manifest.permission.WRITE_EXTERNAL_STORAGE in missing -> R.string.permission_storage
            else -> 0
        }
        ViewCompat.setStateDescription(recordButton, if (hint == 0) null else getString(hint))
        recordButton.setImageResource(if (recording) R.drawable.ic_shutter_stop else R.drawable.ic_shutter_record)
        recordButton.isEnabled = !stoppingRecording && !cameraLoading && !beautyLoading && !importing
        recordButton.alpha = if (recordButton.isEnabled) 1f else 0.52f
        switchCameraButton.isEnabled = !recording && videoCapture != null && hasBothLenses
        editButton.isEnabled = !recording && !importing
        importButton.isEnabled = !recording && !importing
        settingsButton.isEnabled = !recording
    }

    private fun startRecording() {
        if (PreviewPair.ENABLED && LiveAb.blocks(beautyProcessor)) {
            PreviewPair.cancel()
            android.widget.Toast.makeText(this, "正在恢复默认 M3 路径，请稍后再点录像", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (PreviewPair.ENABLED) PreviewPair.cancel()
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
            if (beautyFailedWhileRecording) {
                beautyFailedWhileRecording = false
                cameraProvider?.let { bindCameraUseCases(it, allowBeauty = false) }
            }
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
        private const val KEY_VIDEO_BEAUTY = "level"
        private const val KEY_BEAUTY_ENABLED = "beauty_enabled"
        private const val KEY_SLIM = "slim"
        private const val KEY_EYES = "eyes"
        private const val KEY_FOREHEAD = "forehead"
        private const val KEY_CLASSIC_WHITENING = "classic_whitening"
        private const val KEY_BRIGHTEN = "brighten"
        private const val KEY_RUDDY = "ruddy"
        private const val KEY_TEMPERATURE = "temperature"
        private const val KEY_NOSE = "nose"
        private const val KEY_CHIN = "chin"
        private const val KEY_JAW = "jaw"
        private const val KEY_SHOW_OUTLINE = "show_outline"
        private const val KEY_MT_ENGINE = "mt_engine"
        // Legacy key selects the backend only when a production beauty effect is needed.
        private const val KEY_MT_RT_BACKEND = "mt_rt_passthrough"
    }
}
