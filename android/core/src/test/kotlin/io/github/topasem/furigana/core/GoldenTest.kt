package io.github.topasem.furigana.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

// Compares the Kotlin converter with the Python one, using reference results written by
// android/tools/make_golden.py. Tests that need fonts or the Sudachi dictionary are skipped
// unless they are given (see core/build.gradle.kts), or FURIGANA_REQUIREALL is set.

private fun golden(name: String): String =
    GoldenTest::class.java.classLoader.getResource("golden/$name")!!.readText()

/** -Dfurigana.dict=... or the environment variable FURIGANA_DICT (likewise for the others). */
private fun setting(key: String): String? = System.getProperty(key) ?: System.getenv(key.uppercase().replace('.', '_'))

private val fontDir: File? = setting("furigana.fontDir")?.let(::File)?.takeIf { it.isDirectory }
private val engine: SudachiEngine? by lazy {
    setting("furigana.dict")?.let(::File)?.takeIf { it.isFile }?.let { SudachiEngine(it.toPath()) }
}
private val requireAll = setting("furigana.requireAll") != null

/** Skip the test unless [condition] holds (or fail, when all inputs are required). */
private fun need(message: String, condition: Boolean) =
    if (requireAll) assertTrue(message, condition) else assumeTrue(message, condition)

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
private fun JSONArray.arrays() = (0 until length()).map { getJSONArray(it) }
private fun JSONArray.strings() = (0 until length()).map { getString(it) }
private fun JSONObject.optStr(key: String): String? = if (isNull(key)) null else getString(key)
private fun JSONObject.optDbl(key: String): Double? = if (isNull(key)) null else getDouble(key)

private fun report(failures: List<String>, total: Int) =
    assertTrue("${failures.size} of $total differ:\n" + failures.take(25).joinToString("\n"), failures.isEmpty())

class GoldenTest {
    @Test
    fun counterReadings() {
        val j = JSONObject(golden("numbers.json"))
        val rows = j.getJSONArray("counter_readings").arrays()
        val failures = rows.mapNotNull { e ->
            val n = if (e.isNull(0)) null else e.getLong(0)
            val exp = e.getJSONArray(3)
            val want = CounterReading(exp.getString(0), exp.getString(1), exp.getBoolean(2))
            val got = Numbers.counterReading(n, e.getString(1), e.getBoolean(2))
            if (got != want) "${n}${e.getString(1)} date=${e.getBoolean(2)}: got $got, want $want" else null
        }
        report(failures, rows.size)

        for (e in j.getJSONArray("parse").arrays()) {
            val got = runCatching { Numbers.parseNumber(e.getString(0)) }.getOrElse { "error" }
            val want: Any? = if (e.isNull(1)) null else if (e.get(1) is String) "error" else e.getLong(1)
            assertEquals(e.getString(0), want, got)
        }
        for (e in j.getJSONArray("number_readings").arrays()) {
            assertEquals(e.getString(1), Numbers.numberReading(e.getLong(0)))
        }
        // Same counters, tried in the same order.
        val python = j.getString("counter_pattern").replace("\\", "").split("|")
        val kotlin = Numbers.COUNTER_PATTERN.replace("\\Q", "").replace("\\E", "").split("|")
        assertEquals(python, kotlin)
    }

    @Test
    fun fileNames() {
        val j = JSONObject(golden("names.json"))
        for (e in j.getJSONArray("base_key").arrays()) assertEquals(e.getString(0), e.getString(1), Pairing.baseKey(e.getString(0)))
        for (e in j.getJSONArray("episode_key").arrays()) {
            val want = if (e.isNull(1)) null else e.getJSONArray(1).let { (if (it.isNull(0)) null else it.getInt(0)) to it.getInt(1) }
            assertEquals(e.getString(0), want, Pairing.episodeKey(e.getString(0)))
        }
        val sorted = j.getJSONArray("natural_sorted").strings()
        assertEquals(sorted, sorted.reversed().sortedWith(naturalOrder))
    }

    @Test
    fun fontMetrics() {
        need("set -Pfurigana.fontDir to compare font metrics", fontDir != null)
        var compared = 0
        for (f in JSONArray(golden("fonts.json")).objects()) {
            val file = File(fontDir, f.getString("file"))
            if (!file.isFile) continue
            compared++
            val label = "${file.name}#${f.getInt("index")}"
            val m = FontMetrics(file.path, f.getInt("index"))
            assertEquals("$label upm", f.getInt("upm"), m.upm)
            assertEquals("$label ascent", f.getInt("ascent"), m.ascent)
            assertEquals("$label descent", f.getInt("descent"), m.descent)
            assertEquals("$label kanji_top", f.getDouble("kanji_top"), m.kanjiTop, 0.0)
            assertEquals("$label kanji_bottom", f.getDouble("kanji_bottom"), m.kanjiBottom, 0.0)
            assertEquals("$label kana_top", f.getDouble("kana_top"), m.kanaTop, 0.0)
            assertEquals("$label kana_bottom", f.getDouble("kana_bottom"), m.kanaBottom, 0.0)
            val positions = f.getJSONObject("positions")
            for (text in positions.keys()) {
                val want = positions.getJSONArray(text).let { a -> (0 until a.length()).map { a.getDouble(it) } }
                assertEquals("$label positions of '$text'", want, m.positions(text, 64.0).toList())
            }
            val faces = Fonts.readFaces(file.path).map { it.copy(path = file.name) }
            val wantFaces = f.getJSONArray("faces").objects().map {
                FaceInfo(it.getString("path"), it.getInt("index"), it.getString("family"), it.getJSONArray("names").strings(),
                    it.getInt("weight"), it.getBoolean("italic"), it.getBoolean("japanese"))
            }
            assertEquals("$label faces", wantFaces, faces)
        }
        need("no fonts from fonts.json found in $fontDir", compared > 0)
    }

    private fun readings(key: String, fz: Furiganizer) {
        val rows = JSONObject(golden("readings.json")).getJSONArray(key).arrays()
        val failures = rows.mapNotNull { e ->
            val line = e.getString(0)
            val want = e.getJSONArray(1).arrays().map { Segment(it.getString(0), if (it.isNull(1)) null else it.getString(1)) }
            val got = fz.annotate(line)
            fun show(s: List<Segment>) = s.joinToString("") { if (it.ruby != null) "${it.text}(${it.ruby})" else it.text }
            if (got != want) "$line\n   got  ${show(got)}\n   want ${show(want)}" else null
        }
        report(failures, rows.size)
    }

    private val userDict: Map<String, String> by lazy {
        val d = JSONObject(golden("readings.json")).getJSONObject("user_dict")
        d.keys().asSequence().associateWith { d.getString(it) }
    }

    @Test
    fun readingsPlain() {
        need("set -Pfurigana.dict to compare readings", engine != null)
        readings("plain", Furiganizer(engine!!))
    }

    @Test
    fun readingsKatakanaAndUserDictionary() {
        need("set -Pfurigana.dict", engine != null)
        readings("katakana_user", Furiganizer(engine!!, userDict, builtinFixes = true, katakana = true))
    }

    @Test
    fun readingsWithoutFixes() {
        need("set -Pfurigana.dict", engine != null)
        readings("no_fixes", Furiganizer(engine!!, builtinFixes = false))
    }

    @Test
    fun hugeNumbersDoNotBreakALine() {
        need("set -Pfurigana.dict", engine != null)
        // The Python version fails on these; here the number just gets no furigana.
        val segs = Furiganizer(engine!!).annotate("10000000000000000円を払った")
        assertEquals("10000000000000000円を払った", segs.joinToString("") { it.text })
        assertTrue(segs.any { it.text.contains("払") || it.ruby == "はら" })
    }

    @Test
    fun wholeFiles() {
        need("set -Pfurigana.dict and -Pfurigana.fontDir", fontDir != null && engine != null)
        val inputs = JSONObject(golden("inputs.json"))
        val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "samples/sample.srt").isFile }
        val texts = mapOf(
            "sample" to (decodeSubtitle(File(repo, "samples/sample.srt").readBytes()) to
                decodeSubtitle(File(repo, "samples/sample.en.srt").readBytes())),
            "extra" to (inputs.getString("extra_srt") to inputs.getString("extra_en")),
            "extra_ja_only" to (inputs.getString("extra_srt") to null),
        )
        val cases = JSONArray(golden("ass.json")).objects()
        var compared = 0
        val failures = ArrayList<String>()
        for (c in cases) {
            val o = c.getJSONObject("options")
            val file = File(fontDir, c.getString("font"))
            if (!file.isFile) continue
            compared++
            val opts = RenderOptions(
                playResX = o.getInt("play_res_x"), playResY = o.getInt("play_res_y"),
                fontName = o.getString("font_name"), fontFile = file.path, fontIndex = o.getInt("font_index"),
                bold = o.getBoolean("bold"), fontSize = o.getDouble("font_size"), rubyRatio = o.getDouble("ruby_ratio"),
                marginV = o.getInt("margin_v"), marginH = o.getInt("margin_h"), rubyGap = o.getDouble("ruby_gap"),
                lineGap = o.getDouble("line_gap"), primaryColor = o.getString("primary_color"),
                rubyColor = o.optStr("ruby_color"), outlineColor = o.getString("outline_color"),
                shadowColor = o.getString("shadow_color"), shadowAlpha = o.getInt("shadow_alpha"),
                outline = o.getDouble("outline"), shadow = o.getDouble("shadow"),
                rubyOutline = o.optDbl("ruby_outline"), rubyShadow = o.optDbl("ruby_shadow"),
                secondFont = o.getString("second_font"), secondSize = o.getDouble("second_size"),
                secondColor = o.getString("second_color"),
            )
            val fz = Furiganizer(engine!!, if (c.getBoolean("user_dict")) userDict else emptyMap(),
                builtinFixes = true, katakana = c.getBoolean("katakana"))
            val conv = Converter(opts, fz, Fonts.loadMetrics(file.path, opts.fontIndex))
            val srt = c.getString("srt")
            val (ja, en) = texts.getValue(srt)
            val got = conv.convertText(ja, srt, en)
            val want = c.getString("ass")
            val label = "${file.name}#${opts.fontIndex} ${c.getString("variant")} $srt"
            if (got.ass != want) {
                val g = got.ass.lines()
                val w = want.lines()
                val i = (0 until minOf(g.size, w.size)).firstOrNull { g[it] != w[it] } ?: minOf(g.size, w.size)
                failures += "$label: line ${i + 1}\n   got  ${g.getOrNull(i)}\n   want ${w.getOrNull(i)}"
            }
            assertEquals(label, listOf(c.getInt("cues"), c.getInt("furigana"), c.getInt("second_cues")),
                listOf(got.cues, got.furigana, got.secondCues))
        }
        need("no fonts from ass.json found in $fontDir", compared > 0)
        report(failures, compared)
    }
}

