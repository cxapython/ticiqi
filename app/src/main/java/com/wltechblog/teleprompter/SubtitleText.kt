// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

import org.jsoup.parser.Parser
import java.io.IOException

internal object SubtitleText {
    private const val TIME = "(?:\\d{2,}:)?\\d{2}:\\d{2}[.,]\\d{3}"
    private val timing = Regex("$TIME[ \\t]+-->[ \\t]+$TIME(?:[ \\t]+.*)?")
    private val markup = Regex("</?(?:[biuc]|v|lang|ruby|rt|font)(?:[. \\t][^>]*)?>|<$TIME>", RegexOption.IGNORE_CASE)
    private val separator = Regex("\n[ \\t]*\n(?:[ \\t]*\n)*")

    fun read(source: String, webVtt: Boolean): String {
        val blocks = source.trim().split(separator)
        if (webVtt && !Regex("WEBVTT(?:[ \\t].*)?").matches(blocks.first().substringBefore('\n'))) throw IOException("Missing WEBVTT header")
        return buildString {
            for (block in if (webVtt) blocks.drop(1) else blocks) {
                val lines = block.lines()
                if (webVtt && (lines.first() in setOf("STYLE", "REGION", "NOTE") ||
                        lines.first().startsWith("NOTE ") || lines.first().startsWith("NOTE\t"))) continue
                val index = (0 until minOf(2, lines.size)).firstOrNull { timing.matches(lines[it].trim()) } ?: continue
                for (line in lines.drop(index + 1)) {
                    val text = Parser.unescapeEntities(markup.replace(line, ""), false).trim()
                    if (text.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append(text)
                    }
                }
            }
        }
    }
}
