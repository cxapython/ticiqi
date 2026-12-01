// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import android.util.Xml
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.zip.ZipFile

/** Only reads local text chapters in the package's primary reading order. */
internal object EpubText {
    private const val OCF = "urn:oasis:names:tc:opendocument:xmlns:container"
    private const val OPF = "http://www.idpf.org/2007/opf"

    fun read(file: File, render: (Element) -> String): String = ZipFile(file).use { zip ->
        var remaining = 8 * 1024 * 1024L
        fun entry(path: String): ByteArray {
            val item = zip.getEntry(path) ?: throw IOException("Missing EPUB entry")
            if (item.size !in 0..minOf(remaining, 2L * 1024 * 1024)) throw ScriptDocument.SourceTooLarge()
            remaining -= item.size
            return ByteArray(item.size.toInt()).also { bytes ->
                zip.getInputStream(item).use { stream ->
                    java.io.DataInputStream(stream).readFully(bytes)
                    if (stream.read() != -1) throw ScriptDocument.SourceTooLarge()
                }
            }
        }
        fun visit(path: String, start: (XmlPullParser) -> Unit) {
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                setInput(entry(path).inputStream(), null)
            }
            while (true) when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.DOCDECL -> throw IOException("Unexpected EPUB doctype")
                XmlPullParser.START_TAG -> start(parser)
            }
        }
        var packagePath: String? = null
        visit("META-INF/container.xml") { p ->
            if (packagePath == null && p.namespace == OCF && p.name == "rootfile")
                packagePath = p.getAttributeValue(null, "full-path")
        }
        val path = packagePath ?: throw IOException("Missing EPUB package")
        val base = URI(null, null, "/$path", null)
        val manifest = mutableMapOf<String, Pair<String, String>>()
        val spine = mutableListOf<String>()
        visit(path) { p ->
            if (p.namespace == OPF && p.depth == 3) when (p.name) {
                "item" -> {
                    val id = p.getAttributeValue(null, "id") ?: throw IOException("Missing EPUB id")
                    manifest[id] = Pair(p.getAttributeValue(null, "media-type").orEmpty(), p.getAttributeValue(null, "href").orEmpty())
                }
                "itemref" -> if (p.getAttributeValue(null, "linear") != "no") {
                    if (spine.size >= 1024) throw ScriptDocument.SourceTooLarge()
                    spine += p.getAttributeValue(null, "idref") ?: throw IOException("Missing EPUB idref")
                }
            }
        }
        buildString {
            for (id in spine) {
                val (type, href) = manifest[id] ?: throw IOException("Unknown EPUB idref")
                if (type !in setOf("application/xhtml+xml", "text/html")) continue
                val uri = base.resolve(href).normalize()
                if (uri.isAbsolute || uri.rawAuthority != null || uri.path.startsWith("/../"))
                    throw IOException("Expected a local EPUB chapter")
                val body = Jsoup.parse(entry(uri.path.removePrefix("/")).inputStream(), null, "").body()
                val text = render(body)
                if (text.isNotBlank()) {
                    if (length + text.length + (if (isEmpty()) 0 else 2) > ScriptText.MAX_KIB * 1024) throw ScriptText.TooLarge()
                    if (isNotEmpty()) append("\n\n")
                    append(text)
                }
            }
        }
    }
}
