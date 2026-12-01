// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ScriptDocumentTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val expected = "提词第一段：你好，世界。\n提词第二段：镜头准备。"

    private fun asset(name: String, mime: String? = "application/octet-stream") =
        instrumentation.context.assets.open("imports/$name").use { ScriptDocument.read(context, it, name, mime) }

    private fun read(name: String?, bytes: ByteArray, mime: String? = null) =
        bytes.inputStream().use { ScriptDocument.read(context, it, name, mime) }

    @Test fun legacyWordImportsChineseParagraphs() {
        assertEquals(expected, asset("word-97.doc"))
    }

    @Test fun docxImportsChineseParagraphs() {
        assertEquals(expected, asset("word-openxml.docx"))
    }

    @Test fun pdfImportsChineseTextLayer() {
        assertEquals(expected, asset("text-layer.pdf"))
    }

    @Test fun imageOnlyPdfDoesNotPassAsBlankDraft() {
        assertThrows(ScriptDocument.PdfWithoutText::class.java) { asset("image-only.pdf") }
    }

    @Test fun encryptedPdfIsReported() {
        assertThrows(ScriptDocument.ProtectedDocument::class.java) { asset("protected.pdf") }
    }

    @Test fun openDocumentImportsChineseParagraphs() {
        assertEquals(expected, asset("open-document.odt"))
    }

    @Test fun flatOpenDocumentKeepsParagraphsAndInlineSpaces() {
        val xml = """<office:document xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:text>
            <text:h>序言</text:h><text:p>保持<text:s text:c="2"/>间距<text:line-break/>下一行</text:p>
            </office:text></office:body></office:document>""".trimIndent()
        assertEquals("序言\n保持  间距\n下一行", read("test.fodt", xml.toByteArray()))
    }

    @Test fun plainTextAcceptsUtf8BomUtf16BomAndGb18030() {
        val windowsNewlines = expected.replace("\n", "\r\n")
        assertEquals(expected, read("script.TXT", ("\uFEFF" + windowsNewlines).toByteArray()))
        assertEquals(expected, read("script.txt", windowsNewlines.toByteArray(Charsets.UTF_16)))
        assertEquals(expected, read(null, windowsNewlines.toByteArray(Charset.forName("GB18030")), "text/plain"))
    }

    @Test fun markdownAndHtmlImportReadableText() {
        val markdown = "# 开场\n\n大家 **好**，请看 [镜头](https://example.com)。\n\n- 第一步"
        assertEquals("开场\n大家 好，请看 镜头。\n• 第一步", read("script.md", markdown.toByteArray(), "text/plain"))
        val html = "<h1>开场</h1><p>等 &amp; 看<br>镜头</p><script>alert('skip')</script><p hidden>隐藏</p>"
        assertEquals("开场\n等 & 看\n镜头", read("script", html.toByteArray(), "text/html"))
    }

    @Test fun csvAndTsvKeepDelimiters() {
        assertEquals("一,二\n三,四", read("稿件.csv", "一,二\n三,四".toByteArray()))
        assertEquals("一\t二", read("稿件.tsv", "一\t二".toByteArray()))
    }

    @Test fun docxPreservesInlineTextTabsAndLineBreaks() {
        val xml = """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            <w:body><w:p><w:r><w:t>你好</w:t></w:r><w:r><w:t>&amp;世界</w:t><w:tab/>
            <w:t>下一项</w:t><w:br/><w:t>新行</w:t></w:r></w:p><w:p/><w:p><w:r><w:t>段落</w:t></w:r></w:p></w:body>
            </w:document>""".trimIndent()
        assertEquals("你好&世界\t下一项\n新行\n\n段落", read("script.docx", zip("word/document.xml", xml)))
    }

    @Test fun rejectsUnsupportedCorruptAndOversizeInput() {
        assertThrows(ScriptDocument.Unsupported::class.java) { read("image.png", byteArrayOf(0), "image/png") }
        assertThrows(IOException::class.java) { read("damaged.docx", byteArrayOf(1, 2, 3)) }
        assertThrows(ScriptText.TooLarge::class.java) { read("script.txt", "字".repeat(45_000).toByteArray()) }
        assertThrows(ScriptDocument.SourceTooLarge::class.java) { read("script.txt", ByteArray(513 * 1024)) }
        val oversizedXml = "x".repeat(4 * 1024 * 1024 + 1)
        assertThrows(ScriptDocument.SourceTooLarge::class.java) {
            read("large.docx", zip("word/document.xml", oversizedXml))
        }
        assertFalse(context.cacheDir.list().orEmpty().any { it.startsWith("script-import-") })
    }

    @Test fun officeXmlRejectsDoctype() {
        val xml = """<!DOCTYPE w:document [<!ENTITY payload "unexpected">]>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            <w:body><w:p><w:r><w:t>&payload;</w:t></w:r></w:p></w:body></w:document>""".trimIndent()
        assertThrows(IOException::class.java) { read("script.docx", zip("word/document.xml", xml)) }
    }

    private fun zip(entry: String, xml: String): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            zip.putNextEntry(ZipEntry(entry))
            zip.write(xml.toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()
}
