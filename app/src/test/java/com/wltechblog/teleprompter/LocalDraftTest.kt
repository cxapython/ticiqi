// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalDraftTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun chineseAndEmojiSurviveReloadAndReplacement() {
        val dir = files.newFolder()
        assertEquals("", LocalDraft(dir).load())
        val original = "第一行：普通话\n\n第二行：你好，Camera！🎬\r\n第三行"
        LocalDraft(dir).save(original)
        assertEquals(original, LocalDraft(dir).load())
        LocalDraft(dir).save("更短的稿件")
        assertEquals("更短的稿件", LocalDraft(dir).load())
        LocalDraft(dir).save("")
        assertEquals("", LocalDraft(dir).load())
        assertEquals(listOf("draft.txt"), dir.list()?.toList())
    }

    @Test fun rejectedWriteLeavesPreviousDraftIntact() {
        val dir = files.newFolder()
        val draft = LocalDraft(dir)
        draft.save("保留原稿")
        val oversized = "中".repeat(ScriptText.MAX_KIB * 1024 / 3 + 1)
        assertThrows(ScriptText.TooLarge::class.java) { draft.save(oversized) }
        assertEquals("保留原稿", LocalDraft(dir).load())
        assertEquals(listOf("draft.txt"), dir.list()?.toList())
    }

    @Test fun utf8ImportStripsOnlyLeadingBomAndRejectsInvalidBytes() {
        val draft = "\uFEFF开场\r\n\uFEFF中间的字符不丢失。"
        assertEquals(draft.drop(1), ScriptText.read(draft.byteInputStream(), stripBom = true))
        assertEquals(draft, ScriptText.read(draft.byteInputStream()))
        val invalid = byteArrayOf(0xe4.toByte(), 0xb8.toByte())
        assertThrows(CharacterCodingException::class.java) { ScriptText.read(invalid.inputStream()) }
    }

    @Test fun fileImportEnforcesByteLimit() {
        val limit = ScriptText.MAX_KIB * 1024
        val maximum = "a".repeat(limit)
        assertEquals(maximum, ScriptText.read(maximum.byteInputStream()))
        assertThrows(ScriptText.TooLarge::class.java) {
            ScriptText.read((maximum + "a").byteInputStream())
        }
    }
}
