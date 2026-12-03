package io.github.topasem.furigana.core

// Kanji reading lookup (Sudachi) and furigana alignment (furigana_ass/reading.py).
//
// The entry point is [Furiganizer], which turns a line of Japanese text into a list of
// [Segment]s: runs of text, each optionally carrying a ruby (furigana) reading. Okurigana is
// split off, so 食べる becomes [食(た)][べる].

data class Segment(val text: String, val ruby: String? = null)

data class Token(
    val surface: String,
    val reading: String, // katakana or hiragana; may be empty when unknown
    val pos: String = "", // part of speech, two levels, e.g. 名詞-数詞, 接尾辞-名詞的, 動詞-一般
    val segments: List<Segment>? = null, // furigana already split (numbers + counters)
)

/** A morphological analyser that gives each word its reading. */
interface ReadingEngine {
    val name: String
    fun tokenize(text: String): List<Token>
}

// --- reading alignment -----------------------------------------------------------------

private const val KANJI = 0
private const val KANA = 1
private const val OTHER = 2

private fun runs(surface: String): List<Pair<Int, String>> {
    val out = ArrayList<Pair<Int, String>>()
    for (cp in surface.cps()) {
        val kind = if (isKanji(cp)) KANJI else if (isKana(cp)) KANA else OTHER
        val ch = String(Character.toChars(cp))
        if (out.isNotEmpty() && out.last().first == kind) out[out.size - 1] = kind to (out.last().second + ch)
        else out.add(kind to ch)
    }
    return out
}

/**
 * Split [surface] into segments, giving each kanji run its part of [reading].
 *
 * alignReading("食べる", "タベル") == [Segment("食", "た"), Segment("べる")]
 */
fun alignReading(surface: String, reading: String): List<Segment> {
    if (!hasKanji(surface)) return listOf(Segment(surface))
    val hira = toHiragana(reading)
    if (!isKanaString(hira)) return listOf(Segment(surface)) // reading unknown: no furigana rather than a wrong one

    val runs = runs(surface)

    fun match(other: String): List<String>? {
        val pattern = runs.joinToString("") { (kind, text) ->
            when (kind) {
                KANJI -> "(.+?)"
                KANA -> "(" + Regex.escape(toHiragana(text)) + ")"
                else -> other // digits/latin/symbols: consume their pronunciation, no furigana
            }
        }
        val m = Regex(pattern).matchEntire(hira) ?: return null
        return m.groupValues.drop(1)
    }

    val lazy = match("(.*?)")
    // With digits/latin next to kanji (3人 → さんにん) the split point is unknowable; only accept
    // the match if lazy and greedy matching agree, otherwise use one group ruby (below).
    if (lazy != null && (runs.all { it.first != OTHER } || lazy == match("(.*)"))) {
        return runs.mapIndexed { i, (kind, text) -> Segment(text, if (kind == KANJI) lazy[i] else null) }
    }

    // Fallback: peel off matching kana at both ends, put the rest of the reading over the middle.
    val surf = surface.cps()
    val surfH = toHiragana(surface).cps()
    val h = hira.cps()
    var p = 0
    while (p < surf.size && p < h.size && p < surfH.size && !isKanji(surf[p]) && surfH[p] == h[p]) p++
    var s = 0
    while (s < surf.size - p && s < h.size - p && s < surfH.size &&
        !isKanji(surf[surf.size - 1 - s]) && surfH[surfH.size - 1 - s] == h[h.size - 1 - s]
    ) s++
    val middle = cpString(surf, p, surf.size - s)
    val midReading = cpString(h, p, h.size - s)
    if (midReading.isEmpty()) return listOf(Segment(surface))
    val out = ArrayList<Segment>()
    if (p > 0) out.add(Segment(cpString(surf, 0, p)))
    out.add(Segment(middle, midReading))
    if (s > 0) out.add(Segment(cpString(surf, surf.size - s)))
    return out
}

// --- corrections -------------------------------------------------------------------------

/**
 * Readings that dictionaries commonly get wrong or "technically right but unusual" for dialogue.
 * Applied only when the entry matches whole tokens, so 日本語 / 明日香 are not affected.
 */
val BUILTIN_FIXES: Map<String, String> = linkedMapOf(
    "日本" to "にほん",
    "私" to "わたし",
    "明日" to "あした",
    "一日中" to "いちにちじゅう",
    "一晩中" to "ひとばんじゅう",
    "今日中" to "きょうじゅう",
    "一昨日" to "おととい",
    "一昨年" to "おととし",
    "明後日" to "あさって",
    "明々後日" to "しあさって",
    "明明後日" to "しあさって",
    "三日月" to "みかづき",
    "家中" to "いえじゅう",
    "体中" to "からだじゅう",
    "階" to "かい", // not きざはし (a counter after a number is handled by the number rules)
)

// A lone 何 is なん before these (なんだ, なんで, なんの, なんと, なんて, なんなの ...) and before
// counters (何|年 → なんねん); otherwise なに (なにを, なにが, なにか, なにこれ, なに言って, なに？).
private const val NAN_NEXT = "だでどのとてなねじぞら"

// 何時 is なんじ ("what time") before these words, otherwise いつ ("when": 何時から, 何時まで, 何時か).
private val NANJI_NEXT = setOf(
    "に", "です", "だ", "だっけ", "頃", "ごろ", "過ぎ", "半", "何", "？", "?", "って", "なの", "かな",
    "でしょう", "でしょ", "ぐらい", "くらい",
)

// 辛い is からい (spicy) rather than つらい (painful) when the line talks about food.
private val FOOD = listOf(
    "カレー", "ラーメン", "料理", "味", "食べ", "唐辛子", "とうがらし", "ソース", "キムチ", "麻婆",
    "わさび", "山葵", "胡椒", "スープ", "激辛", "タレ", "鍋", "辛口", "スパイス",
)

// 中 is じゅう ("throughout") after these, ちゅう ("during") after activities (会議中, 仕事中).
private val THROUGHOUT = setOf(
    "世界", "日本", "国", "町", "街", "村", "島", "部屋", "学校", "会社", "店", "東京", "地球",
    "宇宙", "城", "屋敷", "家族", "クラス", "一年", "一日", "一晩", "一週間", "年", "夜", "体",
)
private const val PUNCT = "。、！？!?…「」『』（）()・,.　 "

/** Tokens before index i, back to the start of the clause (stops at punctuation). */
private fun prevClause(tokens: List<Token>, i: Int): Sequence<Token> = sequence {
    for (j in i - 1 downTo 0) {
        val s = tokens[j].surface
        if ((s.length == 1 && s[0] in PUNCT) || (s.isNotEmpty() && s.last() in "。、！？!?")) return@sequence
        yield(tokens[j])
    }
}

private fun applyBuiltinRules(tokens: List<Token>): List<Token> {
    val line = tokens.joinToString("") { it.surface }
    return tokens.mapIndexed { i, t ->
        val nxt = tokens.getOrNull(i + 1)
        val hira = toHiragana(t.reading)
        when {
            t.surface == "何" -> {
                val nan = nxt != null && ((nxt.surface.isNotEmpty() && nxt.surface[0] in NAN_NEXT) ||
                    nxt.pos.startsWith("接尾辞"))
                Token(t.surface, if (nan) "なん" else "なに", t.pos)
            }
            // Sudachi gives the pronunciation ゆう for 言う; furigana should be い.
            t.surface.startsWith("言") && hira.startsWith("ゆ") -> Token(t.surface, "い" + hira.substring(1), t.pos)
            t.surface == "何時" -> {
                // 今何時？ / 何時に会う → なんじ; 何時から / 何時まで → いつ
                val prev = if (i > 0) tokens[i - 1].surface else ""
                val nanji = prev.endsWith("今") || nxt == null || nxt.surface in NANJI_NEXT ||
                    nxt.surface.startsWith("です")
                Token(t.surface, if (nanji) "なんじ" else "いつ", t.pos)
            }
            t.surface.startsWith("開") && hira.startsWith("ひら") && t.pos.startsWith("動詞") -> {
                // 開く: ひらく with an object (店を開いた, 本を開いて); あく otherwise (ドアが開いた, 開いてる).
                if (prevClause(tokens, i).none { it.surface == "を" } && "花" !in line) {
                    Token(t.surface, "あ" + hira.substring(2), t.pos)
                } else t
            }
            t.surface == "人気" && nxt != null && nxt.surface == "の" && i + 2 < tokens.size &&
                tokens[i + 2].surface in setOf("ない", "無い", "なく", "無く", "なかっ", "無かっ") ->
                Token(t.surface, "ひとけ", t.pos) // 人気のない場所 (deserted)
            t.surface.startsWith("辛") && hira.startsWith("つら") && FOOD.any { it in line } ->
                Token(t.surface, "から" + hira.substring(2), t.pos)
            else -> t
        }
    }
}

/** Start offset of every token (and the end of the last), in UTF-16 units. */
private fun offsets(tokens: List<Token>): IntArray {
    val out = IntArray(tokens.size + 1)
    for ((i, t) in tokens.withIndex()) out[i + 1] = out[i] + t.surface.length
    return out
}

private fun indexAt(offsets: IntArray): Map<Int, Int> {
    val m = HashMap<Int, Int>()
    for ((i, off) in offsets.withIndex()) m[off] = i
    return m
}

private val NUMBER_RE = Regex("(?<![0-9０-９.,，．])(${Numbers.NUMBER_PATTERN})(${Numbers.COUNTER_PATTERN})?")
private val COUNTER_PREFIX_RE = Regex("(${Numbers.COUNTER_PATTERN})")
private val FRACTION_RE = Regex("の(?:${Numbers.NUMBER_PATTERN})")
private val MONTH_BEFORE_RE = Regex("(?:[0-9０-９]+|[〇一二三四五六七八九十]+)月$")
private const val KANJI_NUMERALS = "〇零一二三四五六七八九十百千万億兆何"

/** Give number + counter expressions their context-dependent reading (いっぷん, さんぼん, ふつか...). */
private fun applyNumbers(tokens: List<Token>): List<Token> {
    val text = tokens.joinToString("") { it.surface }
    val indexAt = indexAt(offsets(tokens))
    val replace = HashMap<Int, Pair<Int, Token>>() // first token index -> (end index, merged token)

    for (m in NUMBER_RE.findAll(text)) {
        val numText = m.groupValues[1]
        var counter = m.groups[2]?.value ?: ""
        val start = m.range.first
        val numEnd = start + numText.length
        if (start !in indexAt || numEnd !in indexAt) continue // the number is part of a word (一緒, 一人前, 十分だ ...)
        var end = m.range.last + 1
        // The counter must end on a token boundary; try shorter counters (時間目 -> 時間) if not.
        while (counter.isNotEmpty() && end !in indexAt) {
            val shorter = COUNTER_PREFIX_RE.matchAt(counter.dropLast(1), 0)
            counter = shorter?.groupValues?.get(1) ?: ""
            end = numEnd + counter.length
        }
        val i0 = indexAt.getValue(start)
        val i1 = indexAt.getValue(end)
        if (counter.isNotEmpty() && i1 - i0 < 2) continue // one dictionary word (何本, 1人): its own reading is right
        val n = try {
            Numbers.parseNumber(numText)
        } catch (_: IllegalArgumentException) {
            continue
        }
        val isDigits = numText[0] !in KANJI_NUMERALS
        if (counter.isEmpty()) {
            // A bare kanji number: read it ourselves (Sudachi sometimes gives odd ones like 二十 ニトウ).
            if (isDigits || n == null || numText.cpLen() < 2) continue
            val r = Numbers.numberReading(n)
            replace[i0] = i1 to Token(numText, r, "名詞-数詞", listOf(Segment(numText, r)))
            continue
        }
        val reading = if (counter == "分" && FRACTION_RE.matchAt(text.substring(end), 0) != null) {
            CounterReading(if (n != null) Numbers.numberReading(n) else "なん", "ぶん", false) // 三分の一
        } else {
            val date = counter == "日" && MONTH_BEFORE_RE.containsMatchIn(text.substring(0, start))
            Numbers.counterReading(n, counter, date = date)
        }
        val (num, cnt, fused) = reading
        val surface = numText + counter
        val segs = when {
            isDigits && (fused || n!! <= 99) -> listOf(Segment(surface, num + cnt)) // 10分 → じゅっぷん over the whole thing
            isDigits -> listOf(Segment(numText)) + alignReading(counter, cnt) // 2024年: ねん over 年 only
            fused -> listOf(Segment(surface, num + cnt)) // 二日 → ふつか, 一人 → ひとり
            else -> listOf(Segment(numText, num)) + alignReading(counter, cnt) // 三[さん]本[ぼん]
        }
        replace[i0] = i1 to Token(surface, num + cnt, "名詞-数詞", segs)
    }

    val out = ArrayList<Token>()
    var i = 0
    while (i < tokens.size) {
        val r = replace[i]
        if (r != null) {
            out.add(r.second)
            i = r.first
        } else {
            out.add(tokens[i])
            i++
        }
    }
    return out
}

/** 中 after a place or a stretch of time means "throughout": 世界中, 一年中 → じゅう. */
private fun applyNaka(tokens: List<Token>): List<Token> = tokens.mapIndexed { i, t ->
    if (t.surface == "中" && i > 0 && toHiragana(t.reading) == "ちゅう") {
        val prev = tokens[i - 1]
        // 一年中, 1日中, 一晩中 (all year/day/night); not 4月中 (during April) or 3日中に (within 3 days)
        val span = prev.pos == "名詞-数詞" && "一1１".contains(prev.surface.take(1)) &&
            listOf("年", "日", "晩", "週間", "か月", "ヶ月", "カ月").any { prev.surface.endsWith(it) }
        if (prev.surface in THROUGHOUT || span) Token(t.surface, "じゅう", t.pos) else t
    } else t
}

/** Replace runs of whole tokens whose concatenated surface is a key of [table]. */
private fun applyTokenAligned(tokens: List<Token>, table: Map<String, String>): List<Token> {
    if (table.isEmpty()) return tokens
    val maxLen = table.keys.maxOf { it.length }
    val text = tokens.joinToString("") { it.surface }
    val offsets = offsets(tokens)
    val tokenAt = indexAt(offsets)
    val out = ArrayList<Token>()
    var i = 0
    while (i < tokens.size) {
        val start = offsets[i]
        var matched = false
        for (length in minOf(maxLen, text.length - start) downTo 1) {
            val end = start + length
            val key = text.substring(start, end)
            if (end in tokenAt && key in table) {
                out.add(Token(key, table.getValue(key)))
                i = tokenAt.getValue(end)
                matched = true
                break
            }
        }
        if (!matched) {
            out.add(tokens[i])
            i++
        }
    }
    return out
}

private val USER_DICT_SPLIT = uRegex("\t|,|\\s+")

/** Parse `surface<TAB>reading` lines (also accepts `surface,reading` or spaces). `#` starts a comment. */
fun parseUserDict(text: String): Map<String, String> {
    val table = LinkedHashMap<String, String>()
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val parts = USER_DICT_SPLIT.split(line, 2)
        if (parts.size != 2 || parts[1].isBlank()) continue
        val surface = parts[0].trim()
        val reading = toHiragana(parts[1].trim())
        if (surface.isNotEmpty()) table[surface] = reading
    }
    return table
}

// --- main API ------------------------------------------------------------------------------

/**
 * Annotate Japanese text with furigana.
 *
 * @param userDict `{surface: reading}` entries that always win (e.g. character names).
 * @param builtinFixes apply the built-in correction table and context rules.
 * @param katakana output furigana in katakana instead of hiragana.
 */
class Furiganizer(
    private val engine: ReadingEngine,
    userDict: Map<String, String> = emptyMap(),
    val builtinFixes: Boolean = true,
    val katakana: Boolean = false,
) {
    val engineName: String get() = engine.name
    val userDict: Map<String, String> = userDict.filterKeys { it.isNotEmpty() }.mapValues { toHiragana(it.value) }
    private val userRe: Regex? = if (this.userDict.isEmpty()) null else
        Regex(this.userDict.keys.sortedByDescending { it.cpLen() }.joinToString("|") { Regex.escape(it) })

    /** Tokenize with the engine, honouring user-dictionary entries as forced tokens. */
    fun tokenize(text: String): List<Token> {
        val tokens = ArrayList<Token>()
        var pos = 0
        userRe?.findAll(text)?.forEach { m ->
            if (m.range.first > pos) tokens += engineTokens(text.substring(pos, m.range.first))
            tokens += Token(m.value, userDict.getValue(m.value))
            pos = m.range.last + 1
        }
        if (pos < text.length) tokens += engineTokens(text.substring(pos))
        return tokens
    }

    private fun engineTokens(text: String): List<Token> {
        var tokens = engine.tokenize(text)
        if (tokens.joinToString("") { it.surface } != text) {
            // Engines should round-trip; if one does not, keep the text intact without furigana.
            return listOf(Token(text, ""))
        }
        if (builtinFixes) {
            tokens = applyBuiltinRules(tokens)
            tokens = applyTokenAligned(tokens, BUILTIN_FIXES)
            tokens = applyNumbers(tokens)
            tokens = applyNaka(tokens)
        }
        return tokens
    }

    fun annotate(text: String): List<Segment> {
        val segments = ArrayList<Segment>()
        for (tok in tokenize(text)) {
            val parts = tok.segments ?: alignReading(tok.surface, tok.reading)
            for (part in parts) {
                var seg = part
                if (!seg.ruby.isNullOrEmpty() && katakana) seg = seg.copy(ruby = toKatakana(seg.ruby!!))
                if (seg.ruby == null && segments.isNotEmpty() && segments.last().ruby == null) {
                    segments[segments.size - 1] = Segment(segments.last().text + seg.text)
                } else {
                    segments.add(seg)
                }
            }
        }
        return segments
    }
}
