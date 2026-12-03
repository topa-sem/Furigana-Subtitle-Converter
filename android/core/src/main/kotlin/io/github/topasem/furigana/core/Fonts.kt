package io.github.topasem.furigana.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

// Font discovery and text measurement that mirrors how libass / VSFilter size text
// (furigana_ass/fonts.py).
//
// ASS renderers scale a font so that usWinAscent + usWinDescent (the GDI cell height) equals
// the style's Fontsize, and the line box of an \an1/\an2 event spans exactly that height.
// Knowing that, the horizontal advance of every character comes from the font's hmtx table,
// which lets furigana be placed precisely above each kanji with \pos. Kerning is disabled in the
// generated script (Kerning: no) so raw advances are exact.
//
// The Python version reads fonts with fontTools; this is a small OpenType reader that computes
// the same numbers (including exact outline bounds for TrueType, CFF and CFF2 glyphs).

data class FaceInfo(
    val path: String,
    val index: Int,
    val family: String, // legacy family name (name ID 1), what ASS "Fontname" usually refers to
    val names: List<String>, // lower-cased family / full / typographic / PostScript names, all languages
    val weight: Int,
    val italic: Boolean,
    val japanese: Boolean,
)

object Fonts {
    /** Tried in order when no font is chosen: the usual Japanese UI fonts of Windows, macOS, Linux and Android. */
    val PREFERRED_FONTS = listOf(
        "Yu Gothic", "Meiryo", "Hiragino Sans", "Hiragino Kaku Gothic ProN", "Noto Sans CJK JP", "Noto Sans JP",
        "Source Han Sans JP", "Source Han Sans", "IPAexGothic", "IPAGothic", "TakaoPGothic", "VL PGothic",
        "MS Gothic",
    )
    val FONT_EXTS = listOf(".ttf", ".otf", ".ttc", ".otc")

    fun isFontFile(name: String) = FONT_EXTS.any { name.lowercase().endsWith(it) }

    /** Every face in a font file (several for a .ttc collection); empty if the file can't be read. */
    fun readFaces(path: String): List<FaceInfo> = try {
        val bin = Bin.map(path)
        faceOffsets(bin).mapIndexedNotNull { idx, off ->
            try {
                val s = Sfnt(bin, off)
                val records = readNames(s)
                val names = records.filter { it.nameId in setOf(1, 4, 6, 16) }
                    .mapNotNull { it.value?.trim()?.lowercase() }.toSortedSet().toList()
                var weight = 400
                var italic = false
                var japanese = false
                s.off("OS/2")?.let { o ->
                    weight = bin.u16(o + 4)
                    italic = bin.u16(o + 62) and 1 != 0
                    japanese = bin.u32(o + 46) and (1L shl 17) != 0L // Hiragana block
                    if (bin.u16(o) >= 1 && s.len("OS/2") >= 82) {
                        japanese = japanese || bin.u32(o + 78) and (1L shl 17) != 0L // JIS/Japan code page
                    }
                }
                FaceInfo(path, idx, debugName(records, 1) ?: "", names, weight, italic, japanese)
            } catch (_: Exception) {
                null
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** All faces of the font files in [dirs] (and their sub-folders). */
    fun scan(dirs: List<File>): List<FaceInfo> {
        val faces = ArrayList<FaceInfo>()
        for (d in dirs) {
            d.walkTopDown().filter { it.isFile && isFontFile(it.name) }.sortedBy { it.path }
                .forEach { faces += readFaces(it.path) }
        }
        return faces
    }

    /** Pick the face a renderer would most likely use for ASS Fontname/Bold/Italic. */
    fun findFace(faces: List<FaceInfo>, name: String, bold: Boolean = false, italic: Boolean = false): FaceInfo? {
        val key = name.trim().lowercase()
        val want = if (bold) 700 else 400
        var best: FaceInfo? = null
        var bestScore = Int.MAX_VALUE
        for (face in faces) {
            if (key !in face.names) continue
            var score = Math.abs(face.weight - want)
            if (face.italic != italic) score += 1000
            if (face.family.lowercase() != key) score += 150 // matched a typographic/full name only
            if (score < bestScore) {
                best = face
                bestScore = score
            }
        }
        return best
    }

    /** Family names of fonts that cover Japanese. */
    fun japaneseFamilies(faces: List<FaceInfo>): List<String> =
        faces.filter { it.japanese && it.family.isNotEmpty() && !it.family.startsWith("@") }
            .map { it.family }.distinct().sortedBy { it.lowercase() }

    /** Family names of every font (for choosing a font for English text). */
    fun allFamilies(faces: List<FaceInfo>): List<String> =
        faces.filter { it.family.isNotEmpty() && !it.family.startsWith(".") && !it.family.startsWith("@") }
            .map { it.family }.distinct().sortedBy { it.lowercase() }

    /** The first available font of [PREFERRED_FONTS], else any Japanese font, else "Yu Gothic". */
    fun defaultFontName(faces: List<FaceInfo>): String {
        for (name in PREFERRED_FONTS) if (findFace(faces, name) != null) return name
        return japaneseFamilies(faces).firstOrNull() ?: PREFERRED_FONTS[0]
    }

    private val cache = object : LinkedHashMap<Pair<String?, Int>, FontMetrics>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String?, Int>, FontMetrics>?) = size > 8
    }

    /** Cached [FontMetrics] (loading a large CJK font takes a moment). */
    fun loadMetrics(path: String?, index: Int = 0): FontMetrics = synchronized(cache) {
        cache.getOrPut(path to index) { FontMetrics(path, index) }
    }

    /** Metrics of the face a renderer would use; approximate metrics if the font isn't available. */
    fun metricsFor(faces: List<FaceInfo>, name: String, bold: Boolean, fontFile: String? = null, fontIndex: Int = 0): FontMetrics {
        if (fontFile != null) return loadMetrics(fontFile, fontIndex)
        val face = findFace(faces, name, bold = bold)
        return if (face != null) loadMetrics(face.path, face.index) else loadMetrics(null, 0)
    }
}

// --- metrics -------------------------------------------------------------------------------

private const val KANJI_SAMPLE = "漢字国語書間"
private const val KANA_SAMPLE = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをんがぱぼ"

/** Advance widths and vertical metrics of one font face, in libass units. */
class FontMetrics(val path: String?, val index: Int = 0) {
    val upm: Int
    val ascent: Int
    val descent: Int
    val kanjiTop: Double
    val kanjiBottom: Double
    val kanaTop: Double
    val kanaBottom: Double
    private val cmap: CharMap
    private val advances: IntArray // per glyph

    init {
        if (path == null) {
            // Used only when no font file can be found: a generic CJK font shape.
            upm = 1000; ascent = 1000; descent = 250
            cmap = CharMap.EMPTY; advances = IntArray(0)
            kanjiTop = 880.0; kanjiBottom = -120.0
            kanaTop = 850.0; kanaBottom = -80.0
        } else {
            val bin = Bin.map(path)
            val offsets = faceOffsets(bin)
            require(index in offsets.indices) { "No face $index in $path" }
            val s = Sfnt(bin, offsets[index])
            val head = s.need("head")
            val hhea = s.need("hhea")
            upm = bin.u16(head + 18)
            var asc = bin.i16(hhea + 4)
            var desc = -bin.i16(hhea + 6)
            s.off("OS/2")?.let { o ->
                val winAsc = bin.u16(o + 74)
                val winDesc = bin.u16(o + 76)
                if (winAsc + winDesc != 0) {
                    asc = winAsc; desc = winDesc
                }
            }
            ascent = asc; descent = desc
            val numGlyphs = bin.u16(s.need("maxp") + 4)
            cmap = readBestCmap(bin, s, numGlyphs)
            val numH = bin.u16(hhea + 34)
            val hmtx = s.need("hmtx")
            advances = IntArray(numGlyphs) { g -> bin.u16(hmtx + 4 * minOf(g, numH - 1)) }
            val outlines = Outlines(bin, s, numGlyphs)
            val kanji = outlines.inkExtent(cmap, KANJI_SAMPLE)
            val kana = outlines.inkExtent(cmap, KANA_SAMPLE)
            kanjiTop = kanji?.first ?: (0.88 * upm); kanjiBottom = kanji?.second ?: (-0.12 * upm)
            kanaTop = kana?.first ?: (0.85 * upm); kanaBottom = kana?.second ?: (-0.08 * upm)
        }
    }

    val approximate: Boolean get() = path == null

    /** Pixels per font unit at ASS Fontsize [size]. */
    fun scale(size: Double): Double = size / (ascent + descent)

    fun hasChar(cp: Int): Boolean = cmap.glyph(cp).let { it != 0 && it < advances.size }

    fun advanceUnits(cp: Int): Double {
        val g = cmap.glyph(cp)
        if (g != 0 && g < advances.size) return advances[g].toDouble()
        val type = Character.getType(cp)
        if (type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.FORMAT.toInt() || cp in 0xFE00..0xFE0F
        ) return 0.0
        // Not in this font: the renderer will use a fallback font; estimate.
        return if (EastAsianWidth.isWide(cp)) upm.toDouble() else 0.55 * upm
    }

    /** x offset (px) of the start of each character, plus the total width at the end. */
    fun positions(text: String, size: Double): DoubleArray {
        val k = scale(size)
        val cps = text.cps()
        val out = DoubleArray(cps.size + 1)
        var x = 0.0
        for ((i, cp) in cps.withIndex()) {
            x += advanceUnits(cp) * k
            out[i + 1] = x
        }
        return out
    }

    fun width(text: String, size: Double): Double = positions(text, size).last()
}

/** East Asian Width W or F (wide characters missing from the font are estimated as one em). */
internal object EastAsianWidth {
    private val RANGES = intArrayOf(
        0x1100, 0x115F, 0x231A, 0x231B, 0x2329, 0x232A, 0x23E9, 0x23EC, 0x23F0, 0x23F0, 0x23F3, 0x23F3,
        0x25FD, 0x25FE, 0x2614, 0x2615, 0x2648, 0x2653, 0x267F, 0x267F, 0x2693, 0x2693, 0x26A1, 0x26A1,
        0x26AA, 0x26AB, 0x26BD, 0x26BE, 0x26C4, 0x26C5, 0x26CE, 0x26CE, 0x26D4, 0x26D4, 0x26EA, 0x26EA,
        0x26F2, 0x26F3, 0x26F5, 0x26F5, 0x26FA, 0x26FA, 0x26FD, 0x26FD, 0x2705, 0x2705, 0x270A, 0x270B,
        0x2728, 0x2728, 0x274C, 0x274C, 0x274E, 0x274E, 0x2753, 0x2755, 0x2757, 0x2757, 0x2795, 0x2797,
        0x27B0, 0x27B0, 0x27BF, 0x27BF, 0x2B1B, 0x2B1C, 0x2B50, 0x2B50, 0x2B55, 0x2B55,
        0x2E80, 0x303E, 0x3041, 0x33FF, 0x3400, 0x4DBF, 0x4E00, 0x9FFF, 0xA000, 0xA4CF, 0xA960, 0xA97F,
        0xAC00, 0xD7A3, 0xF900, 0xFAFF, 0xFE10, 0xFE19, 0xFE30, 0xFE6F, 0xFF00, 0xFF60, 0xFFE0, 0xFFE6,
        0x16FE0, 0x16FE4, 0x17000, 0x18CFF, 0x1B000, 0x1B2FF, 0x1F004, 0x1F004, 0x1F0CF, 0x1F0CF,
        0x1F18E, 0x1F18E, 0x1F191, 0x1F19A, 0x1F200, 0x1F202, 0x1F210, 0x1F23B, 0x1F240, 0x1F248,
        0x1F250, 0x1F251, 0x1F260, 0x1F265, 0x1F300, 0x1F320, 0x1F32D, 0x1F335, 0x1F337, 0x1F37C,
        0x1F37E, 0x1F393, 0x1F3A0, 0x1F3CA, 0x1F3CF, 0x1F3D3, 0x1F3E0, 0x1F3F0, 0x1F3F4, 0x1F3F4,
        0x1F3F8, 0x1F43E, 0x1F440, 0x1F440, 0x1F442, 0x1F4FC, 0x1F4FF, 0x1F53D, 0x1F54B, 0x1F54E,
        0x1F550, 0x1F567, 0x1F57A, 0x1F57A, 0x1F595, 0x1F596, 0x1F5A4, 0x1F5A4, 0x1F5FB, 0x1F64F,
        0x1F680, 0x1F6C5, 0x1F6CC, 0x1F6CC, 0x1F6D0, 0x1F6D2, 0x1F6D5, 0x1F6D7, 0x1F6DC, 0x1F6DF,
        0x1F6EB, 0x1F6EC, 0x1F6F4, 0x1F6FC, 0x1F7E0, 0x1F7EB, 0x1F7F0, 0x1F7F0, 0x1F90C, 0x1F93A,
        0x1F93C, 0x1F945, 0x1F947, 0x1F9FF, 0x1FA70, 0x1FAFF, 0x20000, 0x2FFFD, 0x30000, 0x3FFFD,
    )

    fun isWide(cp: Int): Boolean {
        if (cp == 0x3000) return true
        var i = 0
        while (i < RANGES.size) {
            if (cp < RANGES[i]) return false
            if (cp <= RANGES[i + 1]) return true
            i += 2
        }
        return false
    }
}

// --- OpenType reading ----------------------------------------------------------------------

/** A font file, memory-mapped, with big-endian readers at absolute offsets. */
internal class Bin(private val buf: ByteBuffer) {
    val size: Int get() = buf.limit()
    fun u8(o: Int) = buf.get(o).toInt() and 0xFF
    fun i8(o: Int) = buf.get(o).toInt()
    fun u16(o: Int) = buf.getShort(o).toInt() and 0xFFFF
    fun i16(o: Int) = buf.getShort(o).toInt()
    fun u32(o: Int): Long = buf.getInt(o).toLong() and 0xFFFFFFFFL
    fun i32(o: Int) = buf.getInt(o)
    fun bytes(o: Int, n: Int): ByteArray = ByteArray(n).also { for (i in 0 until n) it[i] = buf.get(o + i) }

    companion object {
        fun map(path: String): Bin = RandomAccessFile(path, "r").use { f ->
            Bin(f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()))
        }
    }
}

internal fun faceOffsets(b: Bin): List<Int> =
    if (b.size >= 12 && b.u32(0) == 0x74746366L) { // 'ttcf'
        (0 until b.u32(8).toInt()).map { b.u32(12 + 4 * it).toInt() }
    } else listOf(0)

/** The table directory of one face. */
internal class Sfnt(val bin: Bin, dirOffset: Int) {
    private val tables = HashMap<String, IntArray>()

    init {
        val n = bin.u16(dirOffset + 4)
        for (i in 0 until n) {
            val r = dirOffset + 12 + 16 * i
            val tag = String(bin.bytes(r, 4), Charsets.ISO_8859_1)
            tables[tag] = intArrayOf(bin.u32(r + 8).toInt(), bin.u32(r + 12).toInt())
        }
    }

    fun off(tag: String): Int? = tables[tag]?.get(0)
    fun len(tag: String): Int = tables[tag]?.get(1) ?: 0
    fun need(tag: String): Int = off(tag) ?: throw IllegalArgumentException("Font has no '$tag' table")
}

internal class NameRecord(val platform: Int, val encoding: Int, val lang: Int, val nameId: Int, val value: String?)

private val MAC_ROMAN_HIGH = intArrayOf(
    0xC4, 0xC5, 0xC7, 0xC9, 0xD1, 0xD6, 0xDC, 0xE1, 0xE0, 0xE2, 0xE4, 0xE3, 0xE5, 0xE7, 0xE9, 0xE8,
    0xEA, 0xEB, 0xED, 0xEC, 0xEE, 0xEF, 0xF1, 0xF3, 0xF2, 0xF4, 0xF6, 0xF5, 0xFA, 0xF9, 0xFB, 0xFC,
    0x2020, 0xB0, 0xA2, 0xA3, 0xA7, 0x2022, 0xB6, 0xDF, 0xAE, 0xA9, 0x2122, 0xB4, 0xA8, 0x2260, 0xC6, 0xD8,
    0x221E, 0xB1, 0x2264, 0x2265, 0xA5, 0xB5, 0x2202, 0x2211, 0x220F, 0x3C0, 0x222B, 0xAA, 0xBA, 0x3A9, 0xE6, 0xF8,
    0xBF, 0xA1, 0xAC, 0x221A, 0x192, 0x2248, 0x2206, 0xAB, 0xBB, 0x2026, 0xA0, 0xC0, 0xC3, 0xD5, 0x152, 0x153,
    0x2013, 0x2014, 0x201C, 0x201D, 0x2018, 0x2019, 0xF7, 0x25CA, 0xFF, 0x178, 0x2044, 0x20AC, 0x2039, 0x203A, 0xFB01, 0xFB02,
    0x2021, 0xB7, 0x201A, 0x201E, 0x2030, 0xC2, 0xCA, 0xC1, 0xCB, 0xC8, 0xCD, 0xCE, 0xCF, 0xCC, 0xD3, 0xD4,
    0xF8FF, 0xD2, 0xDA, 0xDB, 0xD9, 0x131, 0x2C6, 0x2DC, 0xAF, 0x2D8, 0x2D9, 0x2DA, 0xB8, 0x2DD, 0x2DB, 0x2C7,
)

private fun decodeStrict(bytes: ByteArray, cs: Charset): String? = try {
    cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}

private val SHIFT_JIS: Charset? = listOf("windows-31j", "MS932", "Shift_JIS")
    .firstNotNullOfOrNull { runCatching { Charset.forName(it) }.getOrNull() }

private fun decodeName(platform: Int, encoding: Int, bytes: ByteArray): String? = when {
    platform == 0 || (platform == 3 && encoding in setOf(0, 1, 10)) -> decodeStrict(bytes, Charsets.UTF_16BE)
    platform == 3 && encoding == 2 -> SHIFT_JIS?.let { decodeStrict(bytes, it) }
    platform == 1 && encoding == 0 -> buildString {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            appendCodePoint(if (v < 0x80) v else MAC_ROMAN_HIGH[v - 0x80])
        }
    }
    else -> null
}

internal fun readNames(s: Sfnt): List<NameRecord> {
    val o = s.off("name") ?: return emptyList()
    val b = s.bin
    val count = b.u16(o + 2)
    val strings = o + b.u16(o + 4)
    return (0 until count).map { i ->
        val r = o + 6 + 12 * i
        val platform = b.u16(r)
        val encoding = b.u16(r + 2)
        val len = b.u16(r + 8)
        val value = runCatching { decodeName(platform, encoding, b.bytes(strings + b.u16(r + 10), len)) }.getOrNull()
        NameRecord(platform, encoding, b.u16(r + 4), b.u16(r + 6), value)
    }
}

/** fontTools' name.getDebugName: the English name if there is one, else the last readable one. */
internal fun debugName(records: List<NameRecord>, nameId: Int): String? {
    var some: String? = null
    for (r in records) {
        if (r.nameId != nameId || r.value == null) continue
        some = r.value
        if ((r.platform == 1 && r.lang == 0) || (r.platform == 3 && r.lang == 0x409)) return r.value
    }
    return some
}

/** Code point -> glyph id (0 = not mapped). */
internal class CharMap(private val bmp: IntArray, private val astral: Map<Int, Int>) {
    fun glyph(cp: Int): Int = if (cp in 0..0xFFFF) bmp[cp] else astral[cp] ?: 0

    companion object {
        val EMPTY = CharMap(IntArray(0x10000), emptyMap())
    }
}

/** The cmap subtable fontTools' getBestCmap() would choose. */
internal fun readBestCmap(b: Bin, s: Sfnt, numGlyphs: Int): CharMap {
    val o = s.off("cmap") ?: return CharMap.EMPTY
    val n = b.u16(o + 2)
    val subtables = (0 until n).associate { i ->
        val r = o + 4 + 8 * i
        (b.u16(r) to b.u16(r + 2)) to (o + b.u32(r + 4).toInt())
    }
    val order = listOf(3 to 10, 0 to 6, 0 to 4, 3 to 1, 0 to 3, 0 to 2, 0 to 1, 0 to 0)
    for (key in order) {
        val st = subtables[key] ?: continue
        readCmapSubtable(b, st, numGlyphs)?.let { return it }
    }
    return CharMap.EMPTY
}

private fun readCmapSubtable(b: Bin, o: Int, numGlyphs: Int): CharMap? {
    val bmp = IntArray(0x10000)
    val astral = HashMap<Int, Int>()
    fun put(cp: Int, gid: Int) {
        if (gid == 0) return // fontTools leaves out characters mapped to .notdef
        if (cp in 0..0xFFFF) bmp[cp] = gid else astral[cp] = gid
    }
    when (b.u16(o)) {
        0 -> for (cp in 0 until 256) put(cp, b.u8(o + 6 + cp))
        4 -> {
            val segX2 = b.u16(o + 6)
            val segs = segX2 / 2
            val ends = o + 14
            val starts = ends + segX2 + 2
            val deltas = starts + segX2
            val rangeOffsets = deltas + segX2
            for (i in 0 until segs - 1) { // fontTools skips the last segment (0xFFFF)
                val start = b.u16(starts + 2 * i)
                val end = b.u16(ends + 2 * i)
                val delta = b.u16(deltas + 2 * i)
                val ro = b.u16(rangeOffsets + 2 * i)
                for (cp in start..end) {
                    val gid = if (ro == 0) (cp + delta) and 0xFFFF else {
                        val addr = rangeOffsets + 2 * i + ro + 2 * (cp - start)
                        val g = if (addr + 1 < b.size) b.u16(addr) else 0
                        if (g != 0) (g + delta) and 0xFFFF else 0
                    }
                    put(cp, gid)
                }
            }
        }
        6 -> {
            val first = b.u16(o + 6)
            val count = b.u16(o + 8)
            for (i in 0 until count) put(first + i, b.u16(o + 10 + 2 * i))
        }
        10 -> {
            val first = b.u32(o + 12).toInt()
            val count = b.u32(o + 16).toInt()
            for (i in 0 until count) put(first + i, b.u16(o + 20 + 2 * i))
        }
        12, 13 -> {
            val format = b.u16(o)
            val groups = b.u32(o + 12).toInt()
            for (i in 0 until groups) {
                val r = o + 16 + 12 * i
                val start = b.u32(r).toInt()
                val end = minOf(b.u32(r + 4).toInt(), 0x10FFFF)
                val g = b.u32(r + 8).toInt()
                for (cp in start..end) put(cp, if (format == 12) g + (cp - start) else g)
            }
        }
        else -> return null
    }
    return CharMap(bmp, astral)
}

// --- outline bounds ------------------------------------------------------------------------

/** fontTools' BoundsPen: exact bounds of a glyph outline, curve extrema included. */
internal class BoundsPen {
    var xMin = 0.0; var yMin = 0.0; var xMax = 0.0; var yMax = 0.0
    var hasBounds = false
    private var startX = 0.0; private var startY = 0.0; private var hasStart = false
    private var curX = 0.0; private var curY = 0.0

    private fun update(x: Double, y: Double) {
        if (!hasBounds) {
            xMin = x; yMin = y; xMax = x; yMax = y; hasBounds = true
        } else {
            xMin = minOf(xMin, x); yMin = minOf(yMin, y); xMax = maxOf(xMax, x); yMax = maxOf(yMax, y)
        }
    }

    private fun addMoveTo() {
        if (!hasStart) return
        update(startX, startY)
        hasStart = false
    }

    private fun inRect(x: Double, y: Double) = x in xMin..xMax && y in yMin..yMax

    private fun union(b: DoubleArray) {
        xMin = minOf(xMin, b[0]); yMin = minOf(yMin, b[1]); xMax = maxOf(xMax, b[2]); yMax = maxOf(yMax, b[3])
    }

    fun moveTo(x: Double, y: Double) {
        startX = x; startY = y; hasStart = true
        addMoveTo()
        curX = x; curY = y
    }

    fun lineTo(x: Double, y: Double) {
        addMoveTo()
        update(x, y)
        curX = x; curY = y
    }

    fun curveTo(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double) {
        addMoveTo()
        update(x3, y3)
        if (!inRect(x1, y1) || !inRect(x2, y2)) union(cubicBounds(curX, curY, x1, y1, x2, y2, x3, y3))
        curX = x3; curY = y3
    }

    fun qCurveToOne(x1: Double, y1: Double, x2: Double, y2: Double) {
        addMoveTo()
        update(x2, y2)
        if (!inRect(x1, y1)) union(quadraticBounds(curX, curY, x1, y1, x2, y2))
        curX = x2; curY = y2
    }

    /** BasePen.qCurveTo: off-curve points followed by an on-curve point (or null: all off-curve). */
    fun qCurveTo(xs: DoubleArray, ys: DoubleArray, closedLoop: Boolean) {
        var px = xs.toMutableList()
        var py = ys.toMutableList()
        if (closedLoop) {
            val ix = 0.5 * (px.last() + px.first())
            val iy = 0.5 * (py.last() + py.first())
            moveTo(ix, iy)
            px = (px + ix).toMutableList()
            py = (py + iy).toMutableList()
        }
        val n = px.size - 1
        if (n > 0) {
            for (i in 0 until n - 1) {
                qCurveToOne(px[i], py[i], 0.5 * (px[i] + px[i + 1]), 0.5 * (py[i] + py[i + 1]))
            }
            qCurveToOne(px[n - 1], py[n - 1], px[n], py[n])
        } else {
            lineTo(px[0], py[0])
        }
    }

    companion object {
        private const val EPSILON = 1e-10

        fun quadraticBounds(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double): DoubleArray {
            val cx = x1; val cy = y1
            val bx = (x2 - cx) * 2.0; val by = (y2 - cy) * 2.0
            val ax = x3 - cx - bx; val ay = y3 - cy - by
            val ax2 = ax * 2.0; val ay2 = ay * 2.0
            val roots = ArrayList<Double>()
            if (ax2 != 0.0) roots.add(-bx / ax2)
            if (ay2 != 0.0) roots.add(-by / ay2)
            val pts = ArrayList<Pair<Double, Double>>()
            for (t in roots) if (t >= 0 && t < 1) pts.add((ax * t * t + bx * t + cx) to (ay * t * t + by * t + cy))
            pts.add(x1 to y1); pts.add(x3 to y3)
            return calcBounds(pts)
        }

        private fun solveQuadratic(a: Double, b: Double, c: Double): List<Double> =
            if (Math.abs(a) < EPSILON) {
                if (Math.abs(b) < EPSILON) emptyList() else listOf(-c / b)
            } else {
                val dd = b * b - 4.0 * a * c
                if (dd >= 0.0) {
                    val r = Math.sqrt(dd)
                    listOf((-b + r) / 2.0 / a, (-b - r) / 2.0 / a)
                } else emptyList()
            }

        fun cubicBounds(
            x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double, x4: Double, y4: Double,
        ): DoubleArray {
            val dx = x1; val dy = y1
            val cx = (x2 - dx) * 3.0; val cy = (y2 - dy) * 3.0
            val bx = (x3 - x2) * 3.0 - cx; val by = (y3 - y2) * 3.0 - cy
            val ax = x4 - dx - cx - bx; val ay = y4 - dy - cy - by
            val roots = solveQuadratic(ax * 3.0, bx * 2.0, cx).filter { it >= 0 && it < 1 } +
                solveQuadratic(ay * 3.0, by * 2.0, cy).filter { it >= 0 && it < 1 }
            val pts = ArrayList<Pair<Double, Double>>()
            for (t in roots) {
                pts.add((ax * t * t * t + bx * t * t + cx * t + dx) to (ay * t * t * t + by * t * t + cy * t + dy))
            }
            pts.add(x1 to y1); pts.add(x4 to y4)
            return calcBounds(pts)
        }

        private fun calcBounds(pts: List<Pair<Double, Double>>) = doubleArrayOf(
            pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second },
        )
    }
}

/** An affine transform (xx, xy, yx, yy, dx, dy), as fontTools' Transform. */
private class Xf(val xx: Double, val xy: Double, val yx: Double, val yy: Double, val dx: Double, val dy: Double) {
    fun x(px: Double, py: Double) = xx * px + yx * py + dx
    fun y(px: Double, py: Double) = xy * px + yy * py + dy

    /** this.transform(other): apply [o] first, then this. */
    fun then(o: Xf) = Xf(
        o.xx * xx + o.xy * yx, o.xx * xy + o.xy * yy, o.yx * xx + o.yy * yx, o.yx * xy + o.yy * yy,
        xx * o.dx + yx * o.dy + dx, xy * o.dx + yy * o.dy + dy,
    )

    companion object {
        val IDENTITY = Xf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
    }
}

/** Glyph outlines of one face: TrueType (glyf), CFF or CFF2. */
internal class Outlines(private val b: Bin, s: Sfnt, private val numGlyphs: Int) {
    private val glyf = s.off("glyf")
    private val loca = s.off("loca")
    private val longLoca = s.off("head")?.let { b.i16(it + 50) == 1 } ?: false
    private val cff: Cff? = when {
        glyf != null -> null
        s.off("CFF2") != null -> Cff(b, s.need("CFF2"), cff2 = true)
        s.off("CFF ") != null -> Cff(b, s.need("CFF "), cff2 = false)
        else -> null
    }

    /** (highest top, lowest bottom) of the glyphs for [chars], like fonts._ink_extent. */
    fun inkExtent(cmap: CharMap, chars: String): Pair<Double, Double>? {
        val tops = ArrayList<Double>()
        val bottoms = ArrayList<Double>()
        for (cp in chars.cps()) {
            val g = cmap.glyph(cp)
            if (g == 0) continue
            val pen = BoundsPen()
            try {
                draw(g, pen)
            } catch (_: Exception) {
                continue
            }
            if (pen.hasBounds) {
                bottoms.add(pen.yMin)
                tops.add(pen.yMax)
            }
        }
        if (tops.isEmpty()) return null
        return tops.max() to bottoms.min()
    }

    fun draw(g: Int, pen: BoundsPen) {
        when {
            glyf != null && loca != null -> drawGlyf(g, pen, Xf.IDENTITY, 0)
            cff != null -> cff.draw(g, pen)
            else -> throw IllegalStateException("no outlines")
        }
    }

    private fun glyfRange(g: Int): IntRange {
        require(g < numGlyphs)
        val l = loca!!
        val (a, z) = if (longLoca) b.u32(l + 4 * g).toInt() to b.u32(l + 4 * g + 4).toInt()
        else 2 * b.u16(l + 2 * g) to 2 * b.u16(l + 2 * g + 2)
        return glyf!! + a until glyf + z
    }

    private fun drawGlyf(g: Int, pen: BoundsPen, xf: Xf, depth: Int) {
        require(depth < 16)
        val r = glyfRange(g)
        if (r.isEmpty()) return
        val o = r.first
        val contours = b.i16(o)
        if (contours < 0) {
            drawComposite(o + 10, pen, xf, depth)
            return
        }
        // Simple glyph: end points, instructions, flags, then x and y coordinates.
        val endPts = IntArray(contours) { b.u16(o + 10 + 2 * it) }
        val nPts = if (contours == 0) 0 else endPts.last() + 1
        var p = o + 10 + 2 * contours
        p += 2 + b.u16(p)
        val flags = IntArray(nPts)
        var i = 0
        while (i < nPts) {
            val f = b.u8(p++)
            flags[i++] = f
            if (f and 0x08 != 0) {
                repeat(b.u8(p++)) { if (i < nPts) flags[i++] = f }
            }
        }
        val xs = DoubleArray(nPts)
        var v = 0
        for (k in 0 until nPts) {
            val f = flags[k]
            if (f and 0x02 != 0) { // short
                val d = b.u8(p++)
                v += if (f and 0x10 != 0) d else -d
            } else if (f and 0x10 == 0) {
                v += b.i16(p); p += 2
            }
            xs[k] = v.toDouble()
        }
        val ys = DoubleArray(nPts)
        v = 0
        for (k in 0 until nPts) {
            val f = flags[k]
            if (f and 0x04 != 0) {
                val d = b.u8(p++)
                v += if (f and 0x20 != 0) d else -d
            } else if (f and 0x20 == 0) {
                v += b.i16(p); p += 2
            }
            ys[k] = v.toDouble()
        }
        // Transformed as fontTools' TransformPen would, before the pen sees the points.
        for (k in 0 until nPts) {
            val x = xs[k]
            val y = ys[k]
            xs[k] = xf.x(x, y); ys[k] = xf.y(x, y)
        }
        var start = 0
        for (endPt in endPts) {
            val end = endPt + 1
            drawContour(xs.copyOfRange(start, end), ys.copyOfRange(start, end),
                IntArray(end - start) { flags[start + it] }, pen)
            start = end
        }
    }

    /** fontTools' Glyph.draw for one contour. */
    private fun drawContour(cx: DoubleArray, cy: DoubleArray, fl: IntArray, pen: BoundsPen) {
        val n = cx.size
        if (n == 0) return
        val on = BooleanArray(n) { fl[it] and 0x01 != 0 }
        val cubic = BooleanArray(n) { fl[it] and 0x80 != 0 }
        if (on.none { it }) {
            if (cubic.all { it }) {
                fun mid(a: Double, c: Double) = (a + c) * 0.5
                pen.moveTo(mid(cx[n - 1], cx[0]), mid(cy[n - 1], cy[0]))
                var i = 0
                while (i < n) {
                    val j4 = if (i + 2 < n) i + 2 else 0
                    pen.curveTo(cx[i], cy[i], cx[i + 1], cy[i + 1], mid(cx[i + 1], cx[j4]), mid(cy[i + 1], cy[j4]))
                    i += 2
                }
            } else {
                pen.qCurveTo(cx, cy, closedLoop = true)
            }
        } else {
            // Rotate so the contour ends in an on-curve point, used for the moveTo.
            val first = on.indexOf(true) + 1
            val idx = (first until n) + (0 until first)
            var xs = idx.map { cx[it] }
            var ys = idx.map { cy[it] }
            var ons = idx.map { on[it] }
            var cus = idx.map { cubic[it] }
            pen.moveTo(xs.last(), ys.last())
            while (xs.isNotEmpty()) {
                val next = ons.indexOf(true) + 1
                if (next == 1) {
                    if (xs.size > 1) pen.lineTo(xs[0], ys[0]) // a final lineTo is implied by closePath
                } else if (cus.take(next - 1).any { it }) {
                    var i = 0
                    while (i < next - 3) {
                        pen.curveTo(xs[i], ys[i], xs[i + 1], ys[i + 1],
                            (xs[i + 1] + xs[i + 2]) * 0.5, (ys[i + 1] + ys[i + 2]) * 0.5)
                        i += 2
                    }
                    pen.curveTo(xs[next - 3], ys[next - 3], xs[next - 2], ys[next - 2], xs[next - 1], ys[next - 1])
                } else {
                    pen.qCurveTo(xs.take(next).toDoubleArray(), ys.take(next).toDoubleArray(), closedLoop = false)
                }
                xs = xs.drop(next); ys = ys.drop(next); ons = ons.drop(next); cus = cus.drop(next)
            }
        }
    }

    private fun f2dot14(o: Int) = b.i16(o) / 16384.0

    private fun drawComposite(start: Int, pen: BoundsPen, xf: Xf, depth: Int) {
        var p = start
        do {
            val flags = b.u16(p)
            val glyph = b.u16(p + 2)
            p += 4
            // Point-matched components are not supported by fontTools' drawing either.
            if (flags and 0x0002 == 0) throw UnsupportedOperationException("point-matched component")
            val dx: Int
            val dy: Int
            if (flags and 0x0001 != 0) {
                dx = b.i16(p); dy = b.i16(p + 2); p += 4
            } else {
                dx = b.i8(p); dy = b.i8(p + 1); p += 2
            }
            var xx = 1.0; var xy = 0.0; var yx = 0.0; var yy = 1.0
            when {
                flags and 0x0008 != 0 -> { xx = f2dot14(p); yy = xx; p += 2 }
                flags and 0x0040 != 0 -> { xx = f2dot14(p); yy = f2dot14(p + 2); p += 4 }
                flags and 0x0080 != 0 -> {
                    xx = f2dot14(p); xy = f2dot14(p + 2); yx = f2dot14(p + 4); yy = f2dot14(p + 6); p += 8
                }
            }
            drawGlyf(glyph, pen, xf.then(Xf(xx, xy, yx, yy, dx.toDouble(), dy.toDouble())), depth + 1)
        } while (flags and 0x0020 != 0)
    }
}

/** A CFF or CFF2 table, enough of it to draw glyph outlines (Type 2 charstrings). */
private class Cff(private val b: Bin, private val base: Int, private val cff2: Boolean) {
    /** An INDEX: count entries, each a byte range. */
    inner class Index(start: Int) {
        val count: Int
        private val offSize: Int
        private val offsets: Int
        private val dataBase: Int
        val end: Int

        init {
            count = if (cff2) b.u32(start).toInt() else b.u16(start)
            val hdr = if (cff2) 4 else 2
            if (count == 0) {
                offSize = 0; offsets = 0; dataBase = 0; end = start + hdr
            } else {
                offSize = b.u8(start + hdr)
                offsets = start + hdr + 1
                dataBase = offsets + (count + 1) * offSize - 1
                end = dataBase + offset(count)
            }
        }

        private fun offset(i: Int): Int {
            var v = 0
            for (k in 0 until offSize) v = (v shl 8) or b.u8(offsets + i * offSize + k)
            return v
        }

        fun range(i: Int): IntRange = (dataBase + offset(i)) until (dataBase + offset(i + 1))
    }

    private class Fd(val subrs: Index?, val vsindex: Int)

    private val charStrings: Index
    private val globalSubrs: Index
    private val fds: List<Fd>
    private val fdSelect: Int? // offset of the FDSelect table, if any
    private val regionCounts: IntArray

    init {
        val top: Map<Int, List<Double>>
        if (cff2) {
            val hdrSize = b.u8(base + 2)
            val topLen = b.u16(base + 3)
            top = dict(base + hdrSize, base + hdrSize + topLen)
            globalSubrs = Index(base + hdrSize + topLen)
        } else {
            val hdrSize = b.u8(base + 2)
            val names = Index(base + hdrSize)
            val topDicts = Index(names.end)
            val strings = Index(topDicts.end)
            globalSubrs = Index(strings.end)
            val r = topDicts.range(0)
            top = dict(r.first, r.last + 1)
        }
        charStrings = Index(base + top.getValue(17)[0].toInt())
        val fdArray = top[1236]
        if (fdArray != null) {
            val fdIndex = Index(base + fdArray[0].toInt())
            fds = (0 until fdIndex.count).map { i ->
                val r = fdIndex.range(i)
                privateDict(dict(r.first, r.last + 1)[18])
            }
            val sel = top[1237]?.get(0)?.toInt()
            fdSelect = sel?.let { base + it }
        } else {
            fds = listOf(privateDict(top[18]))
            fdSelect = null
        }
        regionCounts = top[24]?.get(0)?.toInt()?.let { readRegionCounts(base + it) } ?: IntArray(0)
    }

    private fun privateDict(entry: List<Double>?): Fd {
        if (entry == null || entry.size < 2) return Fd(null, 0)
        val size = entry[0].toInt()
        val off = base + entry[1].toInt()
        val p = dict(off, off + size)
        val subrs = p[19]?.get(0)?.toInt()?.let { Index(off + it) }
        return Fd(subrs, p[22]?.get(0)?.toInt() ?: 0)
    }

    /** The font DICT that glyph [g] uses. */
    private fun selectFd(g: Int): Int {
        val o = fdSelect ?: return 0
        when (b.u8(o)) {
            0 -> return b.u8(o + 1 + g)
            3 -> for (i in 0 until b.u16(o + 1)) {
                val r = o + 3 + 3 * i
                if (g >= b.u16(r) && g < b.u16(r + 3)) return b.u8(r + 2)
            }
            4 -> for (i in 0 until b.u32(o + 1).toInt()) {
                val r = o + 5 + 6 * i
                if (g >= b.u32(r) && g < b.u32(r + 6)) return b.u16(r + 4)
            }
        }
        return 0
    }

    /** CFF2 variation store: the number of regions of each ItemVariationData. */
    private fun readRegionCounts(o: Int): IntArray {
        val store = o + 2 // after the uint16 length
        val count = b.u16(store + 6)
        return IntArray(count) { i -> b.u16(store + b.u32(store + 8 + 4 * i).toInt() + 4) }
    }

    /** Parse a DICT into operator -> operands (two-byte operators as 1200 + second byte). */
    private fun dict(start: Int, end: Int): Map<Int, List<Double>> {
        val out = HashMap<Int, List<Double>>()
        val ops = ArrayList<Double>()
        var p = start
        while (p < end) {
            val b0 = b.u8(p++)
            when {
                b0 == 12 -> { out[1200 + b.u8(p++)] = ops.toList(); ops.clear() }
                b0 <= 21 || b0 == 23 || b0 == 22 || b0 == 24 -> { out[b0] = ops.toList(); ops.clear() }
                b0 == 28 -> { ops.add(b.i16(p).toDouble()); p += 2 }
                b0 == 29 -> { ops.add(b.i32(p).toDouble()); p += 4 }
                b0 == 30 -> { // real number in BCD nibbles
                    val sb = StringBuilder()
                    loop@ while (true) {
                        val byte = b.u8(p++)
                        for (nib in intArrayOf(byte shr 4, byte and 0xF)) {
                            when (nib) {
                                in 0..9 -> sb.append(nib)
                                0xA -> sb.append('.')
                                0xB -> sb.append('E')
                                0xC -> sb.append("E-")
                                0xE -> sb.append('-')
                                0xF -> break@loop
                            }
                        }
                    }
                    ops.add(sb.toString().toDoubleOrNull() ?: 0.0)
                }
                b0 in 32..246 -> ops.add((b0 - 139).toDouble())
                b0 in 247..250 -> ops.add(((b0 - 247) * 256 + b.u8(p++) + 108).toDouble())
                b0 in 251..254 -> ops.add((-(b0 - 251) * 256 - b.u8(p++) - 108).toDouble())
                else -> ops.clear()
            }
        }
        return out
    }

    private fun bias(count: Int) = if (count < 1240) 107 else if (count < 33900) 1131 else 32768

    fun draw(g: Int, pen: BoundsPen) {
        require(g < charStrings.count)
        T2(pen, fds.getOrElse(selectFd(g)) { fds[0] }).run(charStrings.range(g))
    }

    /** fontTools' T2OutlineExtractor, for drawing only. */
    private inner class T2(private val pen: BoundsPen, private val fd: Fd) {
        private val stack = ArrayList<Double>()
        private var hintCount = 0
        private var hintMaskBytes = 0
        private var numRegions: Int? = null
        private var sawMoveTo = false
        private var gotWidth = cff2 // CFF2 charstrings never carry a width
        private var x = 0.0
        private var y = 0.0
        private var depth = 0

        fun run(r: IntRange) {
            require(++depth < 32)
            var p = r.first
            val end = r.last + 1
            while (p < end) {
                val b0 = b.u8(p++)
                when {
                    b0 == 28 -> { stack.add(b.i16(p).toDouble()); p += 2 }
                    b0 in 32..246 -> stack.add((b0 - 139).toDouble())
                    b0 in 247..250 -> stack.add(((b0 - 247) * 256 + b.u8(p++) + 108).toDouble())
                    b0 in 251..254 -> stack.add((-(b0 - 251) * 256 - b.u8(p++) - 108).toDouble())
                    b0 == 255 -> { stack.add(b.i32(p) / 65536.0); p += 4 }
                    b0 == 12 -> op(1200 + b.u8(p++))
                    b0 == 19 || b0 == 20 -> { // hintmask / cntrmask
                        if (hintMaskBytes == 0) {
                            countHints()
                            hintMaskBytes = (hintCount + 7) / 8
                        }
                        p += hintMaskBytes
                    }
                    else -> op(b0)
                }
            }
            depth--
        }

        private fun popAll(): List<Double> = stack.toList().also { stack.clear() }

        private fun pop(): Double = stack.removeAt(stack.size - 1)

        private fun popAllWidth(evenOdd: Int = 0): List<Double> {
            var args = popAll()
            if (!gotWidth) {
                if ((evenOdd xor (args.size % 2)) != 0) args = args.drop(1)
                gotWidth = true
            }
            return args
        }

        private fun countHints() {
            hintCount += popAllWidth().size / 2
        }

        private fun moveTo(dx: Double, dy: Double) {
            x += dx; y += dy
            pen.moveTo(x, y)
            sawMoveTo = true
        }

        private fun lineTo(dx: Double, dy: Double) {
            if (!sawMoveTo) moveTo(0.0, 0.0)
            x += dx; y += dy
            pen.lineTo(x, y)
        }

        private fun curveTo(dxa: Double, dya: Double, dxb: Double, dyb: Double, dxc: Double, dyc: Double) {
            if (!sawMoveTo) moveTo(0.0, 0.0)
            val x1 = x + dxa; val y1 = y + dya
            val x2 = x1 + dxb; val y2 = y1 + dyb
            val x3 = x2 + dxc; val y3 = y2 + dyc
            x = x3; y = y3
            pen.curveTo(x1, y1, x2, y2, x3, y3)
        }

        private fun endPath() {
            sawMoveTo = false // closePath adds nothing to the bounds
        }

        private fun vcurve(a: List<Double>): List<Double> {
            val dyc = if (a.size == 5) a[4] else 0.0
            curveTo(0.0, a[0], a[1], a[2], a[3], dyc)
            return if (a.size == 5) emptyList() else a.drop(4)
        }

        private fun hcurve(a: List<Double>): List<Double> {
            val dxc = if (a.size == 5) a[4] else 0.0
            curveTo(a[0], 0.0, a[1], a[2], dxc, a[3])
            return if (a.size == 5) emptyList() else a.drop(4)
        }

        private fun op(code: Int) {
            when (code) {
                1, 3, 18, 23 -> countHints() // hstem, vstem, hstemhm, vstemhm
                21 -> { endPath(); val a = popAllWidth(); moveTo(a[0], a[1]) } // rmoveto
                22 -> { endPath(); moveTo(popAllWidth(1)[0], 0.0) } // hmoveto
                4 -> { endPath(); moveTo(0.0, popAllWidth(1)[0]) } // vmoveto
                5 -> { val a = popAll(); for (i in a.indices step 2) lineTo(a[i], a[i + 1]) } // rlineto
                6, 7 -> { // hlineto, vlineto
                    var horizontal = code == 6
                    for (v in popAll()) {
                        if (horizontal) lineTo(v, 0.0) else lineTo(0.0, v)
                        horizontal = !horizontal
                    }
                }
                8 -> { // rrcurveto
                    val a = popAll()
                    for (i in a.indices step 6) curveTo(a[i], a[i + 1], a[i + 2], a[i + 3], a[i + 4], a[i + 5])
                }
                24 -> { // rcurveline
                    val a = popAll()
                    var i = 0
                    while (i < a.size - 2) { curveTo(a[i], a[i + 1], a[i + 2], a[i + 3], a[i + 4], a[i + 5]); i += 6 }
                    lineTo(a[a.size - 2], a[a.size - 1])
                }
                25 -> { // rlinecurve
                    val a = popAll()
                    val lines = a.size - 6
                    for (i in 0 until lines step 2) lineTo(a[i], a[i + 1])
                    curveTo(a[lines], a[lines + 1], a[lines + 2], a[lines + 3], a[lines + 4], a[lines + 5])
                }
                26 -> { // vvcurveto
                    var a = popAll()
                    var dx1 = 0.0
                    if (a.size % 2 == 1) { dx1 = a[0]; a = a.drop(1) }
                    for (i in a.indices step 4) { curveTo(dx1, a[i], a[i + 1], a[i + 2], 0.0, a[i + 3]); dx1 = 0.0 }
                }
                27 -> { // hhcurveto
                    var a = popAll()
                    var dy1 = 0.0
                    if (a.size % 2 == 1) { dy1 = a[0]; a = a.drop(1) }
                    for (i in a.indices step 4) { curveTo(a[i], dy1, a[i + 1], a[i + 2], a[i + 3], 0.0); dy1 = 0.0 }
                }
                30 -> { // vhcurveto
                    var a = popAll()
                    while (a.isNotEmpty()) {
                        a = vcurve(a)
                        if (a.isNotEmpty()) a = hcurve(a)
                    }
                }
                31 -> { // hvcurveto
                    var a = popAll()
                    while (a.isNotEmpty()) {
                        a = hcurve(a)
                        if (a.isNotEmpty()) a = vcurve(a)
                    }
                }
                10 -> { // callsubr
                    val subrs = fd.subrs ?: throw IllegalStateException("no local subrs")
                    run(subrs.range(pop().toInt() + bias(subrs.count)))
                }
                29 -> run(globalSubrs.range(pop().toInt() + bias(globalSubrs.count))) // callgsubr
                11 -> Unit // return: execution simply reaches the end of the subroutine
                14 -> { // endchar (a seac accent composition is not needed for kana and kanji)
                    endPath()
                    if (popAllWidth().isNotEmpty()) throw UnsupportedOperationException("seac")
                }
                15 -> { // vsindex
                    val vi = pop().toInt()
                    numRegions = regionCounts.getOrElse(vi) { 0 }
                }
                16 -> { // blend: keep the default values (the font's default instance)
                    val regions = numRegions ?: regionCounts.getOrElse(fd.vsindex) { 0 }.also { numRegions = it }
                    val n = pop().toInt()
                    if (regions != 0) repeat(n * regions) { stack.removeAt(stack.size - 1) }
                }
                1235 -> { // flex
                    val a = popAll()
                    curveTo(a[0], a[1], a[2], a[3], a[4], a[5])
                    curveTo(a[6], a[7], a[8], a[9], a[10], a[11])
                }
                1234 -> { // hflex
                    val a = popAll()
                    curveTo(a[0], 0.0, a[1], a[2], a[3], 0.0)
                    curveTo(a[4], 0.0, a[5], -a[2], a[6], 0.0)
                }
                1236 -> { // hflex1
                    val a = popAll()
                    curveTo(a[0], a[1], a[2], a[3], a[4], 0.0)
                    curveTo(a[5], 0.0, a[6], a[7], a[8], -(a[1] + a[3] + 0.0 + 0.0 + a[7]))
                }
                1237 -> { // flex1
                    val a = popAll()
                    val dx = a[0] + a[2] + a[4] + a[6] + a[8]
                    val dy = a[1] + a[3] + a[5] + a[7] + a[9]
                    curveTo(a[0], a[1], a[2], a[3], a[4], a[5])
                    if (Math.abs(dx) > Math.abs(dy)) curveTo(a[6], a[7], a[8], a[9], a[10], -dy)
                    else curveTo(a[6], a[7], a[8], a[9], -dx, a[10])
                }
                else -> popAll() // operators that don't draw
            }
        }
    }
}
