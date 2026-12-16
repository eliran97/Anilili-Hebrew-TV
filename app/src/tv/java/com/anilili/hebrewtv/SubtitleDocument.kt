package com.anilili.hebrewtv

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

internal enum class SubtitleFormat(val mime: String, val extension: String) {
    SRT("application/x-subrip", "srt"),
    VTT("text/vtt", "vtt"),
    ASS("text/x-ssa", "ass");

    companion object {
        fun fromName(name: String) = when (name.substringAfterLast('.').lowercase(Locale.ROOT)) {
            "vtt" -> VTT
            "ass", "ssa" -> ASS
            else -> SRT
        }
    }
}

internal data class TimedLine(val start: Long, val end: Long, val text: String)
internal data class SubtitleDocument(val lines: List<TimedLine>, val vttHeader: String = "WEBVTT")

private val timePair = Regex("""^\s*(\S+)\s+-->\s+(\S+)(?:[ \t]+.*)?$""")
private val blocks = Regex("""\n(?:[ \t]*\n)+""")
private val markup = Regex("""</?(?:[biu]|font|c|v|lang|ruby|rt)(?:[ .][^>]*)?>|<\d[\d:.]*>""", RegexOption.IGNORE_CASE)
private val assOverride = Regex("""\{[^}]*\}""")
private val assDrawing = Regex("""\{[^}]*\\p[1-9]\d*[^}]*\}""")
private val timestamp = Regex("""(?:(\d{1,5}):)?(\d{2}):(\d{2})[.,](\d{2,3})""")

internal fun decodeSubtitles(bytes: ByteArray): String {
    val charset = when {
        bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() ->
            Charsets.UTF_16LE
        bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() ->
            Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
}

internal fun parseSubtitle(input: String): SubtitleDocument {
    val normalized = input.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim()
    val isVtt = normalized.lineSequence().firstOrNull()?.let {
        it == "WEBVTT" || it.startsWith("WEBVTT ") || it.startsWith("WEBVTT\t")
    } == true
    val parts = if (isVtt) blocks.split(normalized) else emptyList()
    val isAss = normalized.lineSequence().any { it.trim().equals("[Events]", ignoreCase = true) }
    val lines = when {
        isAss -> parseAss(normalized)
        isVtt -> parseBlocks(parts.drop(1), vtt = true)
        else -> parseBlocks(blocks.split(normalized), vtt = false)
    }
    require(lines.isNotEmpty()) { "No valid spoken cues in this subtitle file." }
    require(lines.size <= 12_000 && lines.all { it.text.length <= 3_000 }) {
        "This subtitle file exceeds the translation limits."
    }
    val map = parts.firstOrNull()?.lineSequence()?.firstOrNull { it.startsWith("X-TIMESTAMP-MAP=") }
    return SubtitleDocument(lines, listOfNotNull("WEBVTT", map).joinToString("\n"))
}

private fun parseBlocks(parts: List<String>, vtt: Boolean): List<TimedLine> =
    parts.mapNotNull { block ->
        val lines = block.lines()
        if (vtt && (lines.first() in listOf("STYLE", "REGION", "NOTE") ||
                lines.first().startsWith("NOTE ") || lines.first().startsWith("NOTE\t"))) {
            return@mapNotNull null
        }
        val timingIndex = (0..minOf(1, lines.lastIndex)).firstOrNull {
            timePair.matches(lines[it])
        } ?: return@mapNotNull null
        val match = timePair.matchEntire(lines[timingIndex]) ?: return@mapNotNull null
        val start = millis(match.groupValues[1], 3) ?: return@mapNotNull null
        val end = millis(match.groupValues[2], 3) ?: return@mapNotNull null
        val text = lines.drop(timingIndex + 1).joinToString("\n").replace(markup, "")
            .replace("<br>", "\n", ignoreCase = true)
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
            .replace("&lrm;", "\u200e").replace("&rlm;", "\u200f").replace("&amp;", "&").trim()
        TimedLine(start, end, text).takeIf { end > start && text.isNotBlank() }
    }

private fun parseAss(input: String): List<TimedLine> = buildList {
    var events = false
    var columns = emptyList<String>()
    input.lineSequence().forEach { raw ->
        val line = raw.trim()
        if (line.startsWith("[")) {
            events = line.equals("[Events]", ignoreCase = true)
            columns = emptyList()
        }
        if (!events) return@forEach
        val kind = line.substringBefore(':')
        val value = line.substringAfter(':', "").trim()
        when {
            kind.equals("Format", ignoreCase = true) ->
                columns = value.split(',').map { it.trim().lowercase(Locale.ROOT) }
            kind.equals("Dialogue", ignoreCase = true) && columns.lastOrNull() == "text" -> {
                val fields = value.split(',', limit = columns.size)
                if (fields.size != columns.size) return@forEach
                val start = fields.getOrNull(columns.indexOf("start"))?.trim()
                    ?.let { millis(it, 2) } ?: return@forEach
                val end = fields.getOrNull(columns.indexOf("end"))?.trim()
                    ?.let { millis(it, 2) } ?: return@forEach
                val original = fields.last()
                if (assDrawing.containsMatchIn(original)) return@forEach
                val text = original.replace(assOverride, "").replace("\\N", "\n")
                    .replace("\\n", "\n").replace("\\h", " ").trim()
                if (end > start && text.isNotBlank()) add(TimedLine(start, end, text))
            }
        }
    }
}

private fun millis(value: String, precision: Int): Long? {
    val match = timestamp.matchEntire(value) ?: return null
    val (hours, minutes, seconds, fraction) = match.destructured
    if (minutes.toInt() > 59 || seconds.toInt() > 59 || fraction.length != precision) return null
    return ((hours.toLongOrNull() ?: 0) * 3600 + minutes.toLong() * 60 + seconds.toLong()) * 1000 +
        fraction.padEnd(3, '0').toLong()
}

internal fun writeHebrewVtt(document: SubtitleDocument, translated: List<String>): String {
    require(document.lines.size == translated.size)
    return buildString {
        append(document.vttHeader).append("\n\n")
        document.lines.zip(translated).forEach { (cue, text) ->
            append(vttTime(cue.start)).append(" --> ").append(vttTime(cue.end)).append('\n')
            val displayLines = text.lineSequence().map(String::trim).filter(String::isNotBlank)
            displayLines.forEach { line ->
                // Set RTL paragraph direction even for Hebrew captions starting with numbers.
                val clean = line.filterNot { it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
                val hebrew = clean.any { it in '\u0590'..'\u05ff' || it in '\ufb1d'..'\ufb4f' }
                if (hebrew) append('\u200f').append('\u2067')
                append(clean.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                if (hebrew) append('\u2069')
                append('\n')
            }
            append('\n')
        }
    }
}

private fun vttTime(ms: Long) = String.format(
    Locale.ROOT, "%02d:%02d:%02d.%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000,
)
