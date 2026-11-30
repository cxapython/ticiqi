// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.wltechblog.teleprompter.databinding.ActivityDraftEditorBinding
import java.io.IOException

class DraftEditorActivity : AppCompatActivity() {
    private lateinit var binding: ActivityDraftEditorBinding
    private lateinit var draft: LocalDraft
    private var savedDraft: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDraftEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setHomeActionContentDescription(R.string.navigate_back)
        }

        draft = LocalDraft(filesDir)
        try {
            savedDraft = draft.load()
            if (savedInstanceState == null) binding.draftText.setText(savedDraft)
        } catch (_: IOException) {
            toast(R.string.draft_load_error)
            binding.saveButton.isEnabled = false
        }
        binding.pasteButton.setOnClickListener { paste() }
        binding.saveButton.setOnClickListener { save() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = closeEditor()
        })
    }

    override fun onSupportNavigateUp(): Boolean {
        closeEditor()
        return true
    }

    private fun closeEditor() {
        if (binding.draftText.text.toString() == savedDraft.orEmpty()) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.draft_unsaved)
            .setNegativeButton(R.string.draft_keep_editing, null)
            .setPositiveButton(R.string.draft_discard) { _, _ -> finish() }
            .show()
    }

    private fun paste() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
        if (text.isNullOrEmpty()) {
            toast(R.string.draft_no_clip)
            return
        }
        val field = binding.draftText
        val start = minOf(field.selectionStart, field.selectionEnd).coerceAtLeast(0)
        val end = maxOf(field.selectionStart, field.selectionEnd).coerceAtLeast(start)
        val candidate = field.text.replaceRange(start, end, text).toString()
        try {
            ScriptText.encode(candidate)
            field.text.replace(start, end, text)
            field.setSelection(start + text.length)
        } catch (_: ScriptText.TooLarge) {
            showSizeLimit()
        }
    }

    private fun save() {
        try {
            draft.save(binding.draftText.text.toString())
            setResult(RESULT_OK)
            finish()
        } catch (_: ScriptText.TooLarge) {
            showSizeLimit()
        } catch (_: IOException) {
            toast(R.string.draft_save_error)
        }
    }

    private fun showSizeLimit() = Toast.makeText(
        this, getString(R.string.draft_too_large, ScriptText.MAX_KIB), Toast.LENGTH_LONG
    ).show()

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
