package io.github.topasem.furigana.core

import java.text.Normalizer

// Readings of numbers with counters (助数詞), including the sound changes between them
// (furigana_ass/numbers.py).
//
// Counters change their sound depending on the number in front of them: 1分 いっぷん, 2分 にふん,
// 3分 さんぷん; 1本 いっぽん, 3本 さんぼん; 3階 さんがい; 2日 ふつか, 20日 はつか; 4時 よじ ...
// counterReading() returns the reading split into the number part and the counter part, so
// furigana can go over each (三[さん]本[ぼん]) or over the whole expression when the reading can't
// be split sensibly (二日[ふつか], 一人[ひとり]).

data class CounterReading(val num: String, val counter: String, val fused: Boolean)

object Numbers {
    private val DIGIT = listOf("", "いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう")
    private val KANJI_DIGITS = mapOf(
        '〇' to 0, '零' to 0, '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )
    private val SMALL_UNITS = mapOf('十' to 10L, '百' to 100L, '千' to 1000L)
    private val BIG_UNITS = mapOf('万' to 10_000L, '億' to 100_000_000L, '兆' to 1_000_000_000_000L)

    /** Numbers this large have no reading here (the Python version can't read them either). */
    private const val LIMIT = 10_000_000_000_000_000L // 10^16

    /** Digits (with optional thousands commas), kanji numerals, or 何 (how many). */
    const val NUMBER_PATTERN = "[0-9０-９]+(?:[,，][0-9０-９]{3})*|[〇零一二三四五六七八九十百千万億兆]+|何"

    /**
     * '21', '２１', '1,000', '二十一', '二〇二四', '一万二千' -> the number; '何' -> null.
     * Throws [IllegalArgumentException] for text that isn't a number (or is too large to read).
     */
    fun parseNumber(text: String): Long? {
        if (text == "何") return null
        val t = Normalizer.normalize(text, Normalizer.Form.NFKC).replace(",", "")
        if (t.isNotEmpty() && t.all { it in '0'..'9' }) {
            require(t.length <= 16) { text }
            return t.toLong().also { require(it < LIMIT) { text } }
        }
        if (t.length > 1 && t.all { it in KANJI_DIGITS }) { // positional: 二〇二四
            require(t.length <= 16) { text }
            return t.map { KANJI_DIGITS.getValue(it) }.joinToString("").toLong().also { require(it < LIMIT) { text } }
        }
        var total = 0L
        var section = 0L
        var num = 0L
        for (c in t) {
            when (c) {
                in KANJI_DIGITS -> num = KANJI_DIGITS.getValue(c).toLong()
                in SMALL_UNITS -> {
                    section += (if (num != 0L) num else 1L) * SMALL_UNITS.getValue(c)
                    num = 0
                }
                in BIG_UNITS -> {
                    val s = section + num
                    total += (if (s != 0L) s else 1L) * BIG_UNITS.getValue(c)
                    section = 0
                    num = 0
                }
                else -> throw IllegalArgumentException(text)
            }
        }
        val result = total + section + num
        require(result < LIMIT) { text }
        return result
    }

    private fun under10000(value: Long): String {
        var n = value.toInt()
        val sb = StringBuilder()
        val th = n / 1000; n %= 1000
        if (th != 0) sb.append(mapOf(1 to "せん", 3 to "さんぜん", 8 to "はっせん")[th] ?: (DIGIT[th] + "せん"))
        val hu = n / 100; n %= 100
        if (hu != 0) {
            sb.append(mapOf(1 to "ひゃく", 3 to "さんびゃく", 6 to "ろっぴゃく", 8 to "はっぴゃく")[hu] ?: (DIGIT[hu] + "ひゃく"))
        }
        val te = n / 10; n %= 10
        if (te != 0) sb.append(if (te == 1) "" else DIGIT[te]).append("じゅう")
        return sb.append(DIGIT[n]).toString()
    }

    /** Plain reading of a number: 21 -> にじゅういち, 300 -> さんびゃく, 12000 -> いちまんにせん. */
    fun numberReading(value: Long): String {
        if (value == 0L) return "ぜろ"
        var n = value
        val sb = StringBuilder()
        for ((unit, kana) in listOf(1_000_000_000_000L to "ちょう", 100_000_000L to "おく", 10_000L to "まん")) {
            val q = n / unit
            n %= unit
            if (q != 0L) sb.append(under10000(q)).append(kana)
        }
        if (n != 0L) sb.append(under10000(n))
        return sb.toString()
    }

    // --- counters -------------------------------------------------------------------

    private val GEM = mapOf("いち" to "いっ", "ろく" to "ろっ", "はち" to "はっ", "じゅう" to "じゅっ")
    private val P = mapOf('は' to 'ぱ', 'ひ' to 'ぴ', 'ふ' to 'ぷ', 'へ' to 'ぺ', 'ほ' to 'ぽ')
    private val B = mapOf('は' to 'ば', 'ひ' to 'び', 'ふ' to 'ぶ', 'へ' to 'べ', 'ほ' to 'ぼ')
    private val VOICE = mapOf(
        'か' to 'が', 'き' to 'ぎ', 'く' to 'ぐ', 'け' to 'げ', 'こ' to 'ご', 'さ' to 'ざ', 'し' to 'じ',
        'す' to 'ず', 'せ' to 'ぜ', 'そ' to 'ぞ', 'た' to 'だ', 'ち' to 'ぢ', 'つ' to 'づ', 'て' to 'で', 'と' to 'ど',
    )
    private val PLAIN_NUM = mapOf(
        1 to "いち", 2 to "に", 3 to "さん", 4 to "よん", 5 to "ご", 6 to "ろく", 7 to "なな", 8 to "はち",
        9 to "きゅう", 10 to "じゅう",
    )

    private class Spec(
        val forms: Map<Int, Pair<String, String>>,
        var nan: Pair<String, String>,
        val hyakuGem: Boolean,
        val afterN: String?,
        val kind: String,
        val base: String,
    )

    private fun pRow(c: String) = P.getValue(c[0]) + c.substring(1)

    private fun voiced(c: String, how: String): String = when {
        how == "p" && c[0] in P -> P.getValue(c[0]) + c.substring(1)
        how == "voiced" && c[0] in B -> B.getValue(c[0]) + c.substring(1)
        how == "voiced" && c[0] in VOICE -> VOICE.getValue(c[0]) + c.substring(1)
        else -> c
    }

    /**
     * Build the readings 1-10 and 何 for a counter.
     *
     * kind: "plain" (no change), "k" (か行: 1/6/8/10 geminate), "s"/"t" (さ/た行: 1/8/10 geminate),
     *       "h" (は行: 1/6/8/10 geminate and become ぱ行).
     * afterSan: how the counter sounds after さん and なん ("voiced", "p" or null).
     * afterN: how it sounds after せん/まん (h-row only: "b" or "p").
     */
    private fun make(
        base: String, kind: String, afterSan: String? = null, four: String = "よん", seven: String = "なな",
        nine: String = "きゅう", hyakuGem: Boolean? = null, afterN: String? = null, fourP: Boolean = false,
    ): Spec {
        val gemDigits = mapOf("k" to setOf(1, 6, 8, 10), "h" to setOf(1, 6, 8, 10), "s" to setOf(1, 8, 10),
            "t" to setOf(1, 8, 10))[kind] ?: emptySet()
        val forms = LinkedHashMap<Int, Pair<String, String>>()
        for ((d, plain) in PLAIN_NUM) {
            var num = mapOf(4 to four, 7 to seven, 9 to nine)[d] ?: plain
            var c = base
            if (d in gemDigits) {
                num = GEM.getValue(num)
                if (kind == "h") c = pRow(c)
            } else if (d == 3 && afterSan != null) {
                c = voiced(c, afterSan)
            } else if (d == 4 && fourP) { // よんぷん, よんぱく
                c = pRow(c)
            }
            forms[d] = num to c
        }
        val nan = "なん" to (if (afterSan != null) voiced(base, afterSan) else base)
        return Spec(forms, nan, hyakuGem ?: (kind == "k" || kind == "h"), afterN, kind, base)
    }

    private val COUNTERS: Map<String, Spec> = linkedMapOf(
        // は行 counters
        "分" to make("ふん", "h", afterSan = "p", afterN = "p", fourP = true),
        "本" to make("ほん", "h", afterSan = "voiced", afterN = "b"),
        "匹" to make("ひき", "h", afterSan = "voiced", afterN = "b"),
        "杯" to make("はい", "h", afterSan = "voiced", afterN = "b"),
        "泊" to make("はく", "h", afterSan = "p", afterN = "p", fourP = true),
        "発" to make("はつ", "h", afterSan = "p", afterN = "p", fourP = true),
        "歩" to make("ほ", "h", afterSan = "p", afterN = "p"),
        "票" to make("ひょう", "h", afterSan = "voiced", afterN = "b"),
        "敗" to make("はい", "h", afterSan = "p", afterN = "p"),
        // か行
        "個" to make("こ", "k"), "回" to make("かい", "k"), "課" to make("か", "k"), "曲" to make("きょく", "k"),
        "件" to make("けん", "k"), "缶" to make("かん", "k"), "巻" to make("かん", "k"), "校" to make("こう", "k"),
        "階" to make("かい", "k", afterSan = "voiced"), "軒" to make("けん", "k", afterSan = "voiced"),
        "か月" to make("かげつ", "k"), "ヶ月" to make("かげつ", "k"), "ヵ月" to make("かげつ", "k"),
        "カ月" to make("かげつ", "k"), "ケ月" to make("かげつ", "k"), "箇月" to make("かげつ", "k"),
        "箇所" to make("かしょ", "k"), "か所" to make("かしょ", "k"), "ヶ所" to make("かしょ", "k"),
        "カ所" to make("かしょ", "k"), "か国" to make("かこく", "k"), "ヶ国" to make("かこく", "k"),
        "カ国" to make("かこく", "k"),
        // さ行 / た行
        "歳" to make("さい", "s"), "才" to make("さい", "s"), "冊" to make("さつ", "s"),
        "足" to make("そく", "s", afterSan = "voiced"), "週" to make("しゅう", "s"), "周" to make("しゅう", "s"),
        "章" to make("しょう", "s"), "隻" to make("せき", "s"), "席" to make("せき", "s"), "社" to make("しゃ", "s"),
        "種類" to make("しゅるい", "s"), "勝" to make("しょう", "s"), "戦" to make("せん", "s"),
        "頭" to make("とう", "t"), "通" to make("つう", "t"), "点" to make("てん", "t"), "着" to make("ちゃく", "t"),
        "丁" to make("ちょう", "t"), "等" to make("とう", "t"), "棟" to make("とう", "t"),
        // no sound change (but 4/7/9 may be read よ/しち/く)
        "時" to make("じ", "plain", four = "よ", seven = "しち", nine = "く"),
        "月" to make("がつ", "plain", four = "し", seven = "しち", nine = "く"),
        "年" to make("ねん", "plain", four = "よ"),
        "円" to make("えん", "plain", four = "よ"),
        "枚" to make("まい", "plain"), "台" to make("だい", "plain"), "番" to make("ばん", "plain"),
        "度" to make("ど", "plain"), "秒" to make("びょう", "plain"), "号" to make("ごう", "plain"),
        "名" to make("めい", "plain"), "位" to make("い", "plain"), "代" to make("だい", "plain"),
        "倍" to make("ばい", "plain"), "部" to make("ぶ", "plain"), "話" to make("わ", "plain"),
        "列" to make("れつ", "plain"), "割" to make("わり", "plain"), "組" to make("くみ", "plain"),
        "人" to make("にん", "plain", four = "よ"),
        "日" to make("にち", "plain"),
        "羽" to make("わ", "plain"),
        "晩" to make("ばん", "plain"),
    ).also { it.getValue("羽").nan = "なん" to "ば" } // 何羽 なんば

    // Readings that don't follow any rule: (number part, counter part).
    private val SPECIAL: Map<Pair<String, Long>, Pair<String, String>> = mapOf(
        ("人" to 1L) to ("ひと" to "り"), ("人" to 2L) to ("ふた" to "り"),
        ("日" to 2L) to ("ふつ" to "か"), ("日" to 3L) to ("みっ" to "か"), ("日" to 4L) to ("よっ" to "か"),
        ("日" to 5L) to ("いつ" to "か"), ("日" to 6L) to ("むい" to "か"), ("日" to 7L) to ("なの" to "か"),
        ("日" to 8L) to ("よう" to "か"), ("日" to 9L) to ("ここの" to "か"), ("日" to 10L) to ("とお" to "か"),
        ("日" to 14L) to ("じゅうよっ" to "か"), ("日" to 20L) to ("はつ" to "か"),
        ("日" to 24L) to ("にじゅうよっ" to "か"),
        ("歳" to 20L) to ("はた" to "ち"), ("才" to 20L) to ("はた" to "ち"),
        ("羽" to 3L) to ("さん" to "ば"), ("羽" to 6L) to ("ろっ" to "ぱ"), ("羽" to 8L) to ("はっ" to "ぱ"),
        ("羽" to 10L) to ("じゅっ" to "ぱ"),
        ("晩" to 1L) to ("ひと" to "ばん"), ("晩" to 2L) to ("ふた" to "ばん"),
    )

    // Whether furigana should go over number and counter together.
    private val FUSED: Set<Pair<String, Long>> =
        setOf("人" to 1L, "人" to 2L, "歳" to 20L, "才" to 20L, "晩" to 1L, "晩" to 2L) +
            listOf(2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 14L, 20L, 24L).map { "日" to it }

    // Compound counters: base counter + kana suffix (時間 = 時 + かん, 回目 = 回 + め ...).
    private val COMPOUND: Map<String, Pair<String, String>> = linkedMapOf(
        "時間" to ("時" to "かん"), "週間" to ("週" to "かん"), "年間" to ("年" to "かん"), "日間" to ("日" to "かん"),
        "分間" to ("分" to "かん"), "秒間" to ("秒" to "かん"), "年生" to ("年" to "せい"), "年目" to ("年" to "め"),
        "回目" to ("回" to "め"), "番目" to ("番" to "め"), "人目" to ("人" to "め"), "日目" to ("日" to "め"),
        "度目" to ("度" to "め"), "個目" to ("個" to "め"), "杯目" to ("杯" to "め"), "本目" to ("本" to "め"),
        "人分" to ("人" to "ぶん"), "丁目" to ("丁" to "め"), "時半" to ("時" to "はん"),
    )

    // Day-of-month numbers that differ from durations: only 1日 (ついたち vs いちにち).
    private val DATE_SPECIAL = mapOf(1L to ("つい" to "たち"))

    /** Every counter, longest first, as a regex alternation. */
    val COUNTER_PATTERN: String = (COUNTERS.keys + COMPOUND.keys)
        .sortedByDescending { it.length } // stable, like Python's sorted(..., reverse=True)
        .joinToString("|") { Regex.escape(it) }

    private fun tailSplit(n: Long): Triple<Long, Long, String> = when {
        n % 10 != 0L -> Triple(n - n % 10, n % 10, "digit")
        n % 100 != 0L -> Triple(n - n % 100, n % 100, "tens")
        n % 1000 != 0L -> Triple(n - n % 1000, n % 1000, "hundreds")
        else -> Triple(0L, n, "big")
    }

    /** Reading of number [n] (null = 何) with [counter]: (number part, counter part, fused). */
    fun counterReading(n: Long?, counter: String, date: Boolean = false): CounterReading {
        COMPOUND[counter]?.let { (base, suffix) ->
            val r = counterReading(n, base, date = false)
            return CounterReading(r.num, r.counter + suffix, r.fused)
        }
        val spec = COUNTERS.getValue(counter)
        if (n == null) return CounterReading(spec.nan.first, spec.nan.second, false)
        if (counter == "日" && date) DATE_SPECIAL[n]?.let { return CounterReading(it.first, it.second, true) }
        SPECIAL[counter to n]?.let { return CounterReading(it.first, it.second, (counter to n) in FUSED) }
        if (n in 1..10) {
            val (num, cnt) = spec.forms.getValue(n.toInt())
            return CounterReading(num, cnt, false)
        }
        if (n == 0L) return CounterReading("ぜろ", spec.base, false)

        val (head, tail, cls) = tailSplit(n)
        val headKana = if (head != 0L) numberReading(head) else ""
        if (cls == "digit") {
            val t = tail.toInt()
            if (counter == "日") { // 11日 じゅういちにち, 17日 じゅうしちにち, 19日 じゅうくにち
                val num = mapOf(7 to "しち", 9 to "く", 4 to "よっ")[t] ?: PLAIN_NUM.getValue(t)
                return CounterReading(headKana + num, if (t == 4) "か" else "にち", t == 4)
            }
            val (num, cnt) = spec.forms.getValue(t)
            return CounterReading(headKana + num, cnt, false)
        }
        if (cls == "tens") {
            val tens = (tail / 10).toInt()
            val (num10, cnt) = spec.forms.getValue(10)
            return CounterReading(headKana + (if (tens == 1) "" else PLAIN_NUM.getValue(tens)) + num10, cnt, false)
        }
        // Ends in hundreds / thousands / 万: e.g. 100本 ひゃっぽん, 300本 さんびゃっぽん, 1000本 せんぼん.
        var num = numberReading(n)
        var cnt = spec.base
        if (cls == "hundreds" && num.endsWith("く") && spec.hyakuGem) {
            num = num.dropLast(1) + "っ"
            if (spec.kind == "h") cnt = pRow(cnt)
        } else if (num.endsWith("ん") && spec.afterN != null) {
            cnt = voiced(cnt, if (spec.afterN == "p") "p" else "voiced")
        }
        return CounterReading(num, cnt, false)
    }
}
