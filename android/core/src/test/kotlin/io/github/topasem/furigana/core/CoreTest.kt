package io.github.topasem.furigana.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The tests of tests/test_core.py that need neither a dictionary nor a font.
class CoreTest {
    private fun segs(vararg p: Pair<String, String?>) = p.map { Segment(it.first, it.second) }

    @Test
    fun alignReading() {
        val cases = listOf(
            Triple("食べる", "タベル", segs("食" to "た", "べる" to null)),
            Triple("引き出し", "ひきだし", segs("引" to "ひ", "き" to null, "出" to "だ", "し" to null)),
            Triple("お母さん", "おかあさん", segs("お" to null, "母" to "かあ", "さん" to null)),
            Triple("日本語", "ニホンゴ", segs("日本語" to "にほんご")),
            Triple("3人だ", "サンニンダ", segs("3人" to "さんにん", "だ" to null)), // ambiguous split: group ruby
            Triple("Tシャツ屋", "ティーシャツヤ", segs("T" to null, "シャツ" to null, "屋" to "や")),
            Triple("ひらがな", "ひらがな", segs("ひらがな" to null)),
            Triple("漢字", "", segs("漢字" to null)), // unknown reading: no furigana
            Triple("漢字", "漢字", segs("漢字" to null)), // reading is not kana: no furigana
            Triple("人々", "ひとびと", segs("人々" to "ひとびと")),
            Triple("𠮷野", "よしの", segs("𠮷野" to "よしの")),
        )
        for ((surface, reading, expected) in cases) assertEquals(surface, expected, alignReading(surface, reading))
    }

    @Test
    fun alignReadingFallbackKeepsMatchingOkurigana() {
        // Reading doesn't match the kana inside the word; outer okurigana still split off.
        val s = alignReading("一ケ月だ", "いっかげつだ")
        assertEquals(Segment("だ"), s.last())
        assertEquals("いっかげつ", s.first().ruby)
    }

    @Test
    fun numbersAndDates() {
        assertEquals(listOf(21L, 21L, 1000L, 21L, 2024L, 12000L),
            listOf("21", "２１", "1,000", "二十一", "二〇二四", "一万二千").map { Numbers.parseNumber(it) })
        assertNull(Numbers.parseNumber("何"))
        assertEquals("いちまんにせん", Numbers.numberReading(12000))
        assertEquals(CounterReading("つい", "たち", true), Numbers.counterReading(1, "日", date = true)) // 4月1日
        assertEquals("いちにち", Numbers.counterReading(1, "日").let { it.num + it.counter }) // one day
    }

    @Test
    fun parseSrtTolerant() {
        val text = "﻿1\r\n00:00:01,000 --> 00:00:02,500\r\n<i>こんにちは</i>\r\n\r\n" +
            "2\n00:00:03.5 --> 00:00:04,000 X1:0\n{\\an8}上の字幕\\N二行目\n" +
            "3\n00:01:00,000 --> 00:01:01,000\n続き\n"
        val cues = parseSrt(text).map(::cleanCueText)
        assertEquals(listOf(1000 to 2500, 3500 to 4000, 60000 to 61000), cues.map { it.startMs to it.endMs })
        assertEquals(listOf("こんにちは"), cues[0].lines)
        assertEquals(listOf("上の字幕", "二行目"), cues[1].lines)
        assertEquals(8, cues[1].alignment)
        assertEquals(listOf("続き"), cues[2].lines)
    }

    @Test
    fun assUnsafeCharactersAreNeutralised() {
        val cue = cleanCueText(parseSrt("1\n00:00:00,000 --> 00:00:01,000\na{b}c\\d\n")[0])
        assertTrue('{' !in cue.lines[0] && '\\' !in cue.lines[0])
    }

    @Test
    fun htmlEntities() {
        assertEquals("a & b < c > \"d\" é ’  ", Html.unescape("a &amp; b &lt; c &gt; &quot;d&quot; &#233; &#x2019; &nbsp;"))
        assertEquals("&x", Html.unescape("&ampx"))
        assertEquals("&unknown;", Html.unescape("&unknown;"))
        assertEquals("€", Html.unescape("&#128;"))
    }

    @Test
    fun decodesShiftJisAndUtf16() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\n漢字を読む\n"
        assertEquals(text, decodeSubtitle(text.toByteArray(charset("windows-31j"))))
        assertEquals(text, decodeSubtitle(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)))
        assertEquals(text, decodeSubtitle(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()))
        assertEquals(text, decodeSubtitle(text.toByteArray(charset("EUC-JP"))))
    }

    @Test
    fun assTimeAndColor() {
        assertEquals("1:02:03.46", assTime(3_723_456))
        assertEquals("&H000080FF", assColor("#FF8000"))
        assertEquals("&H80000000", assColor("#000000", 0x80))
        assertEquals("1.01", num(1.005 + 1e-9))
        assertEquals("0.12", num(0.125)) // half to even, as Python formats
        assertEquals("0", num(-0.001))
    }

    @Test
    fun spreadRemovesOverlapsAndKeepsOrder() {
        val items = listOf(100.0 to 80.0, 120.0 to 80.0, 400.0 to 40.0)
        val centres = spread(items, 0.0, 1000.0, 4.0)
        val lr = centres.zip(items).map { (c, it) -> (c - it.second / 2) to (c + it.second / 2) }
        for ((a, b) in lr.zipWithNext()) assertTrue(a.second + 4 <= b.first + 1e-6)
        assertEquals(400.0, centres[2], 0.0) // untouched item stays put
        assertEquals(110.0, (centres[0] + centres[1]) / 2, 1e-6) // cluster centred on its members
    }

    @Test
    fun userDictionary() {
        val d = parseUserDict("# names\n炭治郎\tたんじろう\n鬼殺隊,キサツタイ\n承る うけたまわる\n\nbroken\n")
        assertEquals(mapOf("炭治郎" to "たんじろう", "鬼殺隊" to "きさつたい", "承る" to "うけたまわる"), d)
    }

    // --- English (second) track pairing -------------------------------------------------

    private val srtJa = "1\n00:00:01,000 --> 00:00:02,000\n漢字を読む\n"
    private val srtEn = "1\n00:00:01,000 --> 00:00:03,000\nI went to Tokyo by myself today.\n"
    private val srtZh = "1\n00:00:01,000 --> 00:00:03,000\n我今天一个人去了东京。\n"

    @Test
    fun languageDetection() {
        assertTrue(Pairing.isJapaneseText(srtJa))
        assertTrue(!Pairing.isJapaneseText(srtEn))
        assertTrue(!Pairing.isJapaneseText(srtZh)) // kanji but no kana: Chinese
    }

    @Test
    fun pairingByNameEpisodeAndFolder() {
        fun f(folder: String, name: String) = SubFile("$folder/$name", name, folder)
        val ja1 = f("show", "ep01.ja.srt")
        val en1 = f("show", "ep01.en.srt")
        val ja2 = f("show", "[Group] Show - 02 (1080p).srt")
        val en2 = f("show", "Show.S01E02.1080p.WEB.AAC2.0.H.264.eng.srt")
        val ja3 = f("show", "ep03.srt")
        val en3 = f("show/English", "ep03.srt") // en/English/Subs sub-folder
        val ja4 = f("show", "ep04.srt") // no English
        val auto = Pairing.pair(listOf(ja1, ja2, ja3, ja4), emptyList()) { listOf(en1, en2, en3) }
        assertEquals(mapOf(ja1 to en1, ja2 to en2, ja3 to en3, ja4 to null), auto)

        // A separate folder of English subtitles, matched by episode number.
        val e1 = f("english", "Show 1x01.srt")
        val e2 = f("english", "Show 1x02.srt")
        assertEquals(mapOf(ja1 to e1, ja2 to e2), Pairing.pair(listOf(ja1, ja2), listOf(e1, e2)))
        // One Japanese file + one chosen English file always pair.
        assertEquals(mapOf(ja4 to e2), Pairing.pair(listOf(ja4), listOf(e2)))
    }
}
