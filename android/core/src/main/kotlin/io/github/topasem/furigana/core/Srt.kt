package io.github.topasem.furigana.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

// SRT reading/parsing and subtitle-text cleanup (furigana_ass/srt.py).

class Cue(
    val index: Int,
    val startMs: Int,
    var endMs: Int,
    val text: String, // raw text, lines separated by "\n"
) {
    // filled by cleanCueText()
    var lines: List<String> = emptyList()
    var alignment: Int = 2 // numpad-style ASS alignment (1..9)
}

private fun charsetOrNull(vararg names: String): Charset? =
    names.firstNotNullOfOrNull { runCatching { Charset.forName(it) }.getOrNull() }

private fun decodeStrict(data: ByteArray, cs: Charset): String? = try {
    cs.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(data)).toString()
} catch (_: CharacterCodingException) {
    null
}

/** Decode a subtitle file, guessing the encoding (UTF-8/16 with BOM, UTF-8, Shift-JIS, EUC-JP). */
fun decodeSubtitle(data: ByteArray): String {
    fun startsWith(vararg b: Int) = data.size >= b.size && b.indices.all { data[it] == b[it].toByte() }
    if (startsWith(0xEF, 0xBB, 0xBF)) return String(data, 3, data.size - 3, Charsets.UTF_8)
    if (startsWith(0xFF, 0xFE)) return String(data, 2, data.size - 2, Charsets.UTF_16LE)
    if (startsWith(0xFE, 0xFF)) return String(data, 2, data.size - 2, Charsets.UTF_16BE)
    val candidates = listOfNotNull(
        Charsets.UTF_8,
        charsetOrNull("windows-31j", "MS932", "Shift_JIS"),
        charsetOrNull("EUC-JP"),
    )
    for (cs in candidates) decodeStrict(data, cs)?.let { return it }
    return String(data, Charsets.UTF_8)
}

private const val TS = "(\\d+):(\\d{1,2}):(\\d{1,2})(?:[,.](\\d{1,3}))?"
private val ARROW_RE = uRegex("$TS\\s*-->\\s*$TS")

private fun toMs(h: String, m: String, s: String, frac: String): Int {
    val ms = (frac.ifEmpty { "0" }).padEnd(3, '0').take(3).toInt()
    return ((h.toInt() * 60 + m.toInt()) * 60 + s.toInt()) * 1000 + ms
}

private fun isDigits(s: String) = s.isNotEmpty() && s.all { it.isDigit() }

/** Parse SRT text into cues. Tolerant of missing indices, extra blank lines and odd separators. */
fun parseSrt(text: String): List<Cue> {
    val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    val cues = ArrayList<Cue>()
    var i = 0
    val n = lines.size
    while (i < n) {
        val m = ARROW_RE.find(lines[i])
        if (m == null) {
            i++
            continue
        }
        val g = m.groupValues
        val start = toMs(g[1], g[2], g[3], g[4])
        val end = toMs(g[5], g[6], g[7], g[8])
        i++
        val body = ArrayList<String>()
        while (i < n && lines[i].trim().isNotEmpty()) {
            // A new cue started without a separating blank line.
            if (ARROW_RE.containsMatchIn(lines[i])) break
            if (isDigits(lines[i].trim()) && i + 1 < n && ARROW_RE.containsMatchIn(lines[i + 1])) break
            body.add(lines[i])
            i++
        }
        cues.add(Cue(cues.size + 1, start, maxOf(start, end), body.joinToString("\n")))
    }
    return cues
}

// --- text cleanup ----------------------------------------------------------------------

private val HTML_TAG_RE = uRegex("</?\\s*(?:i|b|u|s|font|span|ruby|rt|rp)\\b[^>]*>", ignoreCase = true)
private val ASS_BLOCK_RE = Regex("\\{[^}]*\\}")
private val AN_RE = Regex("\\\\an([1-9])")
private val A_LEGACY_RE = Regex("\\\\a(\\d{1,2})(?!\\d)")
private val INVISIBLE_RE = Regex("[​-‏‪-‮⁠-⁩﻿]")
private val LEGACY_ALIGN = mapOf(1 to 1, 2 to 2, 3 to 3, 5 to 7, 6 to 8, 7 to 9, 9 to 4, 10 to 5, 11 to 6)

/** Replace characters ASS renderers would interpret with look-alikes. */
fun assSafe(text: String): String = text.replace('{', '｛').replace('}', '｝').replace('\\', '＼')

/** Strip formatting, detect {\anN} alignment and split into display lines. */
fun cleanCueText(cue: Cue): Cue {
    var text = cue.text
    var alignment = 2
    for (block in ASS_BLOCK_RE.findAll(text)) {
        val m = AN_RE.find(block.value)
        if (m != null) {
            alignment = m.groupValues[1].toInt()
        } else {
            val legacy = A_LEGACY_RE.find(block.value)?.groupValues?.get(1)?.toInt()
            if (legacy != null && legacy in LEGACY_ALIGN) alignment = LEGACY_ALIGN.getValue(legacy)
        }
    }
    text = ASS_BLOCK_RE.replace(text, "")
    text = text.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
    text = HTML_TAG_RE.replace(text, "")
    text = Html.unescape(text)
    text = INVISIBLE_RE.replace(text, "")
    text = assSafe(text)
    cue.lines = text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    cue.alignment = alignment
    return cue
}

/** HTML character references, as Python's html.unescape handles them in subtitles. */
object Html {
    private val CHARREF = Regex("&(#[0-9]+;?|#[xX][0-9a-fA-F]+;?|[^\t\n\u000c <&#;]{1,32};?)")

    // The common named references (Python knows all of HTML5's; subtitles use few).
    private val NAMED: Map<String, String> = buildMap {
        val withLegacy = mapOf(
            "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "nbsp" to " ", "copy" to "©",
            "reg" to "®", "deg" to "°", "times" to "×", "middot" to "·", "laquo" to "«", "raquo" to "»",
            "yen" to "¥", "sect" to "§", "para" to "¶", "plusmn" to "±", "divide" to "÷", "iexcl" to "¡",
            "iquest" to "¿", "acute" to "´", "micro" to "µ", "cent" to "¢", "pound" to "£",
        )
        for ((k, v) in withLegacy) {
            put(k, v)
            put("$k;", v)
        }
        val semicolonOnly = mapOf(
            "apos" to "'", "hellip" to "…", "mdash" to "—", "ndash" to "–", "lsquo" to "‘", "rsquo" to "’",
            "ldquo" to "“", "rdquo" to "”", "bull" to "•", "trade" to "™", "hearts" to "♥", "star" to "☆",
            "larr" to "←", "rarr" to "→", "uarr" to "↑", "darr" to "↓", "thinsp" to " ", "ensp" to " ",
            "emsp" to " ", "zwnj" to "‌", "zwj" to "‍", "lrm" to "‎", "rlm" to "‏",
            "prime" to "′", "Prime" to "″", "sim" to "∼", "infin" to "∞", "ne" to "≠", "le" to "≤", "ge" to "≥",
        )
        for ((k, v) in semicolonOnly) put("$k;", v)
    }

    // Numeric references to C1 controls mean Windows-1252 characters.
    private val INVALID_CHARREFS = mapOf(
        0x00 to "�", 0x0d to "\r", 0x80 to "€", 0x81 to "\u0081", 0x82 to "‚", 0x83 to "ƒ", 0x84 to "„",
        0x85 to "…", 0x86 to "†", 0x87 to "‡", 0x88 to "ˆ", 0x89 to "‰", 0x8a to "Š", 0x8b to "‹", 0x8c to "Œ",
        0x8d to "\u008d", 0x8e to "Ž", 0x8f to "\u008f", 0x90 to "\u0090", 0x91 to "‘", 0x92 to "’", 0x93 to "“",
        0x94 to "”", 0x95 to "•", 0x96 to "–", 0x97 to "—", 0x98 to "˜", 0x99 to "™", 0x9a to "š", 0x9b to "›",
        0x9c to "œ", 0x9d to "\u009d", 0x9e to "ž", 0x9f to "Ÿ",
    )

    private fun invalidCodepoint(n: Int) =
        n in 0x1..0x8 || n in 0xe..0x1f || n in 0x7f..0x9f || n in 0xfdd0..0xfdef || n == 0xb ||
            (n and 0xfffe) == 0xfffe

    fun unescape(s: String): String {
        if ('&' !in s) return s
        return CHARREF.replace(s) { m ->
            val ref = m.groupValues[1]
            if (ref[0] == '#') {
                val digits = ref.trimEnd(';')
                val num = (if (digits[1] == 'x' || digits[1] == 'X') digits.substring(2).toBigInteger(16)
                else digits.substring(1).toBigInteger()).let { if (it > 0x10FFFF.toBigInteger()) -1 else it.toInt() }
                when {
                    num in INVALID_CHARREFS -> INVALID_CHARREFS.getValue(num)
                    num < 0 || num in 0xD800..0xDFFF -> "�"
                    invalidCodepoint(num) -> ""
                    else -> String(Character.toChars(num))
                }
            } else {
                NAMED[ref] ?: run {
                    // The longest known name at the start (e.g. "&ampx" -> "&x").
                    for (x in ref.length - 1 downTo 2) {
                        NAMED[ref.substring(0, x)]?.let { return@run it + ref.substring(x) }
                    }
                    "&$ref"
                }
            }
        }
    }
}
