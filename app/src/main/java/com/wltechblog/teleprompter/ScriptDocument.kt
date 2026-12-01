// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.content.Context
import android.util.Xml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.hwpf.OldWordFileFormatException
import org.apache.poi.hwpf.extractor.Word6Extractor
import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.poifs.storage.BATBlock
import org.apache.poi.poifs.storage.HeaderBlock
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeVisitor
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipFile

internal object ScriptDocument {
    private const val WORD = "application/msword"
    private const val WORD_XML = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private const val PDF = "application/pdf"
    private const val ODT = "application/vnd.oasis.opendocument.text"
    private const val FODT = "application/vnd.oasis.opendocument.text-flat-xml"
    private const val MARKDOWN = "text/markdown"
    private const val SOURCE_MIB = 16
    const val MAX_PDF_PAGES = 300
    private const val MAX_XML_BYTES = 4 * 1024 * 1024
    private const val MAX_WORD_BUFFER_BYTES = 24L * 1024 * 1024
    private const val MAX_TEXT_SOURCE_BYTES = 512 * 1024
    private const val MAX_DRAFT_CHARS = ScriptText.MAX_KIB * 1024

    val pickerMimeTypes = arrayOf(
        "text/*", WORD, WORD_XML, PDF, ODT, FODT, "application/markdown", "application/csv",
        "application/xhtml+xml", "application/octet-stream",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        "application/vnd.ms-word.document.macroenabled.12",
        "application/vnd.ms-word.template.macroenabled.12",
        "application/vnd.oasis.opendocument.text-template",
        "application/epub+zip",
        "application/x-subrip",
        "application/srt",
        "text/vtt",
        "text/srt"
    )

    private enum class Kind { TXT, DOC, DOCX, PDF, MD, HTML, ODT, FODT, EPUB, SRT, VTT }
    class Unsupported : IOException()
    class SourceTooLarge : IOException()
    class TooManyPages : IOException()
    class PdfWithoutText : IOException()
    class ProtectedDocument : IOException()

    fun read(context: Context, input: InputStream, name: String?, mime: String?): String {
        val kind = kindOf(name, mime) ?: throw Unsupported()
        val result = when (kind) {
            Kind.EPUB -> withLocalFile(context, input) { EpubText.read(it, ::renderBody) }
            Kind.SRT, Kind.VTT -> SubtitleText.read(decodeText(input), webVtt = kind == Kind.VTT)
            Kind.TXT -> decodeText(input)
            Kind.MD -> {
                val markdown = decodeText(input)
                readHtml(HtmlRenderer.builder().build().render(Parser.builder().build().parse(markdown)))
            }
            Kind.HTML -> readHtml(decodeText(input))
            Kind.FODT -> readOfficeXml(CappedInput(input, MAX_XML_BYTES), word = false)
            Kind.DOCX, Kind.ODT -> withLocalFile(context, input) { file ->
                ZipFile(file).use { zip ->
                    val entry = zip.getEntry(if (kind == Kind.DOCX) "word/document.xml" else "content.xml")
                        ?: throw IOException("Missing document body")
                    if (entry.size > MAX_XML_BYTES) throw SourceTooLarge()
                    zip.getInputStream(entry).use {
                        readOfficeXml(CappedInput(it, MAX_XML_BYTES), word = kind == Kind.DOCX)
                    }
                }
            }
            Kind.DOC -> withLocalFile(context, input, ::readBinaryWord)
            Kind.PDF -> withLocalFile(context, input) { readPdf(context, it) }
        }
        ScriptText.encode(result) // Preserve the editor's UTF-8 limit for all formats.
        return result
    }

    private fun kindOf(name: String?, mime: String?): Kind? {
        when (name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)) {
            "txt", "text", "log", "csv", "tsv" -> return Kind.TXT
            "md", "markdown", "mdown", "mkd" -> return Kind.MD
            "htm", "html", "xhtml" -> return Kind.HTML
            "doc", "dot" -> return Kind.DOC
            "docx", "docm", "dotx", "dotm" -> return Kind.DOCX
            "pdf" -> return Kind.PDF
            "epub" -> return Kind.EPUB
            "srt" -> return Kind.SRT
            "vtt" -> return Kind.VTT
            "odt", "ott" -> return Kind.ODT
            "fodt" -> return Kind.FODT
        }
        return when (mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
            WORD -> Kind.DOC
            WORD_XML,
            "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
            "application/vnd.ms-word.document.macroenabled.12",
            "application/vnd.ms-word.template.macroenabled.12" -> Kind.DOCX
            PDF -> Kind.PDF
            ODT, "application/vnd.oasis.opendocument.text-template" -> Kind.ODT
            "application/epub+zip" -> Kind.EPUB
            "application/x-subrip", "application/srt", "text/srt" -> Kind.SRT
            "text/vtt" -> Kind.VTT
            FODT -> Kind.FODT
            MARKDOWN, "text/x-markdown", "application/markdown" -> Kind.MD
            "text/html", "application/xhtml+xml" -> Kind.HTML
            "text/plain", "text/csv", "text/tab-separated-values", "application/csv" -> Kind.TXT
            else -> null
        }
    }

    private fun decodeText(input: InputStream): String {
        val bytes = CappedInput(input, MAX_TEXT_SOURCE_BYTES).readBytes()
        fun startsWith(a: Int, b: Int) = bytes.size >= 2 &&
            bytes[0].toInt() and 0xff == a && bytes[1].toInt() and 0xff == b
        fun decode(charset: Charset, offset: Int = 0) = charset.newDecoder()
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        val text = when {
            startsWith(0xff, 0xfe) -> decode(Charsets.UTF_16LE, 2)
            startsWith(0xfe, 0xff) -> decode(Charsets.UTF_16BE, 2)
            bytes.size >= 3 && startsWith(0xef, 0xbb) && bytes[2].toInt() and 0xff == 0xbf ->
                decode(Charsets.UTF_8, 3)
            else -> try {
                decode(Charsets.UTF_8)
            } catch (_: CharacterCodingException) {
                decode(Charset.forName("GB18030"))
            }
        }
        if (text.any { it.isISOControl() && it !in "\t\r\n\u000C" }) {
            throw IOException("Not a text document")
        }
        return text.replace("\r\n", "\n").replace('\r', '\n')
    }

    private fun readHtml(html: String): String = renderBody(Jsoup.parse(html).body())

    private fun renderBody(body: Element): String {
        body.select("script, style, template, noscript, [hidden]").remove()
        val out = StringBuilder()
        fun newline() {
            while (out.lastOrNull() == ' ') out.setLength(out.length - 1)
            if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
        }
        body.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when (node) {
                    is TextNode -> {
                        val text = node.text()
                        val needsTrim = out.lastOrNull()?.isWhitespace() != false
                        out.append(if (needsTrim) text.trimStart() else text)
                    }
                    is Element -> {
                        val tag = node.normalName()
                        if (node.isBlock || tag == "br") newline()
                        if (tag == "li") out.append("• ")
                    }
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element) when (node.normalName()) {
                    "td", "th" -> if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
                    else -> if (node.isBlock) newline()
                }
            }
        })
        return out.toString().trim()
    }

    private fun readOfficeXml(input: InputStream, word: Boolean): String {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(input, null)
        }
        fun wordNamespace(ns: String) = ns == "http://schemas.openxmlformats.org/wordprocessingml/2006/main" ||
            ns == "http://purl.oclc.org/ooxml/wordprocessingml/main"
        val odfOffice = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"
        val odfText = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"
        val out = StringBuilder()
        fun append(text: String) {
            if (text.length > MAX_DRAFT_CHARS - out.length) throw ScriptText.TooLarge()
            out.append(text)
        }
        var body = 0
        var foundBody = false
        var paragraph = 0
        var textRun = 0
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.DOCDECL -> throw IOException("Document type declarations are not supported")
                XmlPullParser.START_TAG -> {
                    val ns = parser.namespace
                    val tag = parser.name
                    if (word && wordNamespace(ns) && tag == "body" && parser.depth == 2 ||
                        !word && ns == odfOffice && tag == "text" && parser.depth == 3
                    ) {
                        body = parser.depth
                        foundBody = true
                    } else if (body != 0 && word && wordNamespace(ns)) {
                        when (tag) {
                            "p" -> if (paragraph == 0) paragraph = parser.depth
                            "t" -> if (paragraph != 0) textRun = parser.depth
                            "tab" -> if (paragraph != 0) append("\t")
                            "br", "cr" -> if (paragraph != 0) append("\n")
                            "noBreakHyphen" -> if (paragraph != 0) append("‑")
                        }
                    } else if (body != 0 && !word && ns == odfText) {
                        when (tag) {
                            "p", "h" -> if (paragraph == 0) paragraph = parser.depth
                            "tab" -> if (paragraph != 0) append("\t")
                            "line-break" -> if (paragraph != 0) append("\n")
                            "s" -> if (paragraph != 0) {
                                val count = parser.getAttributeValue(odfText, "c")?.toLongOrNull() ?: 1
                                if (count > MAX_DRAFT_CHARS - out.length) throw ScriptText.TooLarge()
                                if (count > 0) append(" ".repeat(count.toInt()))
                            }
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    if (textRun != 0 || !word && paragraph != 0) {
                        append(parser.text ?: throw IOException("Unresolved XML entity"))
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.depth == textRun) textRun = 0
                    if (parser.depth == paragraph) {
                        append("\n")
                        paragraph = 0
                    }
                    if (parser.depth == body) body = 0
                }
            }
        }
        if (!foundBody) throw IOException("Missing document body")
        return out.toString().trimEnd('\n')
    }

    @Suppress("DEPRECATION") // Word6Extractor is only used as the fallback for Word 6/95 files.
    private fun readBinaryWord(file: File): String = try {
        val fs = file.inputStream().buffered().use { input ->
            input.mark(4096)
            // POIFS sizes its in-memory buffer from the FAT count, not the actual file size.
            val header = HeaderBlock(input)
            if (BATBlock.calculateMaximumSize(header) > MAX_WORD_BUFFER_BYTES) throw SourceTooLarge()
            input.reset()
            POIFSFileSystem(input)
        }
        fs.use {
            if (fs.root.hasEntry("EncryptedPackage")) throw ProtectedDocument()
            val paragraphs = try {
                WordExtractor(fs).apply { setCloseFilesystem(false) }.use { it.paragraphText }
            } catch (_: OldWordFileFormatException) {
                Word6Extractor(fs).apply { setCloseFilesystem(false) }.use { it.paragraphText }
            }
            paragraphs.joinToString("\n") { paragraph ->
                WordExtractor.stripFields(paragraph.trimEnd('\r', '\n'))
                    .replace('\r', '\n').replace('\u000B', '\n').replace('\u000C', '\n')
                    .replace('\u0007', '\t').filter { !it.isISOControl() || it in "\t\n" }
            }.trimEnd('\n')
        }
    } catch (_: EncryptedDocumentException) {
        throw ProtectedDocument()
    }

    private fun readPdf(context: Context, file: File): String {
        PDFBoxResourceLoader.init(context.applicationContext)
        val memory = MemoryUsageSetting.setupMixed(2L * 1024 * 1024, 32L * 1024 * 1024)
            .setTempDir(context.cacheDir)
        try {
            PDDocument.load(file, memory).use { pdf ->
                if (!pdf.currentAccessPermission.canExtractContent()) throw ProtectedDocument()
                if (pdf.numberOfPages > MAX_PDF_PAGES) throw TooManyPages()
                val out = StringBuilder()
                PDFTextStripper().apply { sortByPosition = true }.writeText(pdf, object : Writer() {
                    override fun write(chars: CharArray, offset: Int, length: Int) {
                        if (length > MAX_DRAFT_CHARS - out.length) throw ScriptText.TooLarge()
                        out.append(chars, offset, length)
                    }
                    override fun flush() = Unit
                    override fun close() = Unit
                })
                val text = out.toString().trim().ifBlank { throw PdfWithoutText() }
                return buildString(text.length) {
                    // Some Chinese PDF fonts map common characters to Kangxi radicals.
                    // Normalize just those glyphs; leave full-width punctuation intact.
                    text.forEach { char ->
                        if (char in '\u2F00'..'\u2FD5') append(Normalizer.normalize(char.toString(), Normalizer.Form.NFKC))
                        else append(char)
                    }
                }
            }
        } catch (_: InvalidPasswordException) {
            throw ProtectedDocument()
        }
    }

    private inline fun <T> withLocalFile(context: Context, input: InputStream, read: (File) -> T): T {
        val file = File.createTempFile("script-import-", ".tmp", context.cacheDir)
        try {
            file.outputStream().use { CappedInput(input, SOURCE_MIB * 1024 * 1024).copyTo(it) }
            return read(file)
        } finally {
            file.delete()
        }
    }

    private class CappedInput(private val input: InputStream, private var remaining: Int) : InputStream() {
        override fun read(): Int = input.read().also { if (it >= 0 && --remaining < 0) throw SourceTooLarge() }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            input.read(buffer, offset, minOf(length, remaining + 1)).also {
                if (it > 0) {
                    remaining -= it
                    if (remaining < 0) throw SourceTooLarge()
                }
            }
    }
}
