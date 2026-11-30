// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** One private draft. A same-directory rename on Android replaces it atomically. */
internal class LocalDraft(private val directory: File) {
    private val file = File(directory, "draft.txt")

    fun load(): String = try {
        file.inputStream().use { ScriptText.read(it) }
    } catch (error: FileNotFoundException) {
        if (file.exists()) throw error
        ""
    }

    fun save(text: String) {
        val bytes = ScriptText.encode(text)
        val temporary = File.createTempFile("draft-", ".tmp", directory)
        try {
            temporary.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            if (!temporary.renameTo(file)) throw IOException("Draft replacement failed")
        } finally {
            temporary.delete()
        }
    }
}
