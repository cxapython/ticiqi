// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/** Common UTF-8 byte limit for the file picker and editor; independent of Android. */
internal object ScriptText {
    const val MAX_KIB = 128
    private const val MAX_BYTES = MAX_KIB * 1024

    class TooLarge : IOException()

    fun encode(text: String): ByteArray = text.toByteArray(Charsets.UTF_8).also {
        if (it.size > MAX_BYTES) throw TooLarge()
    }

    fun read(input: InputStream, stripBom: Boolean = false): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (bytes.size() + count > MAX_BYTES) throw TooLarge()
            bytes.write(buffer, 0, count)
        }
        val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        return if (stripBom) decoded.removePrefix("\uFEFF") else decoded
    }
}
