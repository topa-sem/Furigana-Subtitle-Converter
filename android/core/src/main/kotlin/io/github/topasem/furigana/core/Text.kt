package io.github.topasem.furigana.core

import java.text.Normalizer

// Character classes and kana conversion (furigana_ass/reading.py).
//
// Like the Python version, text is handled as Unicode code points where positions matter, so
// kanji outside the BMP (CJK Extension B, U+20000+) count as one character.

fun isKanji(cp: Int): Boolean =
    cp in 0x4E00..0x9FFF ||      // CJK Unified Ideographs
        cp in 0x3400..0x4DBF ||  // Extension A
        cp in 0xF900..0xFAFF ||  // Compatibility Ideographs
        cp in 0x20000..0x3FFFF || // Extensions B..
        cp == '々'.code || cp == '〆'.code || cp == '〇'.code || cp == 'ヶ'.code

fun hasKanji(s: String): Boolean = s.cps().any(::isKanji)

internal fun isKana(cp: Int): Boolean =
    cp in 0x3041..0x309F || cp in 0x30A0..0x30FF || cp in 0x31F0..0x31FF || cp in 0xFF66..0xFF9F

/** Katakana to hiragana. NFKC first, so half-width katakana (ｶﾀｶﾅ) is handled too. */
fun toHiragana(s: String): String {
    val n = Normalizer.normalize(s, Normalizer.Form.NFKC)
    val sb = StringBuilder(n.length)
    for (c in n) sb.append(if (c.code in 0x30A1..0x30F6) (c.code - 0x60).toChar() else c)
    return sb.toString()
}

fun toKatakana(s: String): String {
    val sb = StringBuilder(s.length)
    for (c in s) sb.append(if (c.code in 0x3041..0x3096) (c.code + 0x60).toChar() else c)
    return sb.toString()
}

internal fun isKanaString(s: String): Boolean =
    s.isNotEmpty() && s.cps().all { isKana(it) || it == 'ー'.code || it == '〜'.code || it == '～'.code }

/** The code points of a string. */
fun String.cps(): IntArray = codePoints().toArray()

/** Length in code points (Python's ``len``). */
fun String.cpLen(): Int = codePointCount(0, length)

internal fun cpString(cps: IntArray, from: Int = 0, to: Int = cps.size): String =
    String(cps, from, maxOf(0, to - from))

/** Python's ``round(x, 2)``: round half to even on the exact binary value. */
internal fun pyRound2(x: Double): Double =
    java.math.BigDecimal(x).setScale(2, java.math.RoundingMode.HALF_EVEN).toDouble()

/** Python's ``round(x)`` to an integer (half to even). */
internal fun pyRound(x: Double): Int = Math.rint(x).toInt()

// Python's \d \s \w \b match any Unicode digit/space/letter. The desktop JVM needs the (?U) flag
// for that; Android's regex engine (ICU) always works that way and rejects the flag.
private val UNICODE_FLAG = runCatching { Regex("(?U)x") }.isSuccess

/** A regex whose character classes are Unicode-aware, as in Python, on the JVM and on Android. */
internal fun uRegex(pattern: String, ignoreCase: Boolean = false): Regex {
    val p = if (UNICODE_FLAG) "(?U)$pattern" else pattern
    return if (ignoreCase) Regex(p, RegexOption.IGNORE_CASE) else Regex(p)
}
