package io.github.topasem.furigana.core

// Find the translation subtitle (e.g. English) that belongs to each Japanese subtitle
// (furigana_ass/pairing.py).
//
// Files are told apart by their text (Japanese subtitles contain kana) and matched by name
// (ep01.ja.srt <-> ep01.en.srt) or, failing that, by episode number
// ([Group] Show - 01.srt <-> Show.S01E01.1080p.WEB.en.srt).
//
// On Android files are content URIs, not paths, so this works on [SubFile]s: a file name plus
// the folder it is in, if known.

/** A subtitle file: [id] identifies it (a path or URI), [folder] is its folder's id, if known. */
data class SubFile(val id: String, val name: String, val folder: String?)

object Pairing {
    private val LANG_TAGS = setOf(
        "ja", "jp", "jpn", "jap", "japanese", "日本語",
        "en", "eng", "english", "en-us", "en-gb",
        "zh", "chi", "chs", "cht", "zho", "chinese", "ko", "kor", "korean", "es", "spa", "spanish",
        "fr", "fre", "fra", "french", "de", "ger", "deu", "german", "pt", "por", "pt-br", "it", "ita",
        "ru", "rus", "id", "ind", "indonesian", "ms", "may", "msa", "malay", "vi", "vie", "th", "tha",
        "ar", "ara", "nl", "pl", "tr", "sv", "fi", "da", "no",
        "sdh", "cc", "hi", "forced", "full", "default", "sub", "subs", "subtitle", "subtitles",
    )
    private val TAG_RE = LANG_TAGS.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    /** Folder names that hold translation subtitles next to the Japanese ones. */
    val SECOND_DIRS = setOf("en", "eng", "english", "subs", "subtitles", "sub")

    /** True if the subtitle text is Japanese (has kana and mostly Japanese script). */
    fun isJapaneseText(srtText: String): Boolean {
        val text = parseSrt(srtText).joinToString("") { it.text }
        var kana = 0
        var kanji = 0
        var latin = 0
        for (ch in text) {
            if (ch in 'ぁ'..'ヿ') kana++
            if (ch in '一'..'鿿') kanji++
            if (ch.code < 128 && ch.isLetter()) latin++
        }
        return kana > 0 && (kana + kanji).toDouble() / maxOf(1, kana + kanji + latin) >= 0.2
    }

    private fun stem(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    private val LANG_PART = Regex("[a-z]{2}(-[a-z]{2,4})?")
    private val BRACKET_TAG = uRegex("[\\s._\\-]*[\\[(](?:$TAG_RE)[\\])]$")
    private val TRAILING_TAG = uRegex("[\\s._\\-]+(?:$TAG_RE)$")
    private val SEPARATORS = uRegex("[\\s._\\-]+")

    /** File name without extension and language/caption tags: "Ep 01.en.sdh.srt" -> "ep 01". */
    fun baseKey(name: String): String {
        val parts = stem(name).lowercase().split(".").toMutableList()
        while (parts.size > 1 && (parts.last() in LANG_TAGS || LANG_PART.matches(parts.last()))) parts.removeAt(parts.size - 1)
        var key = parts.joinToString(".")
        // "Show - 01 [eng]", "Show 01 (English)", "Show_01_jpn"
        key = BRACKET_TAG.replace(key, "")
        key = TRAILING_TAG.replace(key, "")
        return SEPARATORS.replace(key, " ").trim()
    }

    private val GROUPS = Regex("\\[[^\\]]*\\]|\\([^)]*\\)")
    private val SXXEXX = uRegex("s(\\d{1,2})\\s*[._-]?\\s*e(\\d{1,4})")
    private val NXNN = uRegex("(?<!\\d)(\\d{1,2})x(\\d{2,3})(?!\\d)")
    private val DAI_WA = uRegex("第\\s*(\\d+)\\s*[話话回集]")
    private val EPISODE = uRegex("(?:^|[^a-z])(?:episode|ep|e)\\s*[._-]?\\s*(\\d{1,4})(?!\\d)")
    private val CODECS = uRegex("[xh]\\.?26[45]|(?:aac|ac3|e?ac-?3|ddp?|dts|flac|opus)\\s*\\d(?:\\.\\d)?")
    private val LONE_NUMBER = uRegex("(?<![\\da-z])(\\d{1,3})(?!\\d|p\\b|bit|x\\d)")

    /** (season, episode) found in a file name, e.g. S01E05 -> (1, 5), "Show - 05" -> (null, 5). */
    fun episodeKey(fileName: String): Pair<Int?, Int>? {
        var name = GROUPS.replace(stem(fileName).lowercase(), " ") // [Group] [1080p] (CRC32) ...
        SXXEXX.find(name)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        NXNN.find(name)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        DAI_WA.find(name)?.let { return null to it.groupValues[1].toInt() }
        EPISODE.find(name)?.let { return null to it.groupValues[1].toInt() }
        // Last stand-alone 1-3 digit number, ignoring codecs/audio/resolution (H.264, AAC2.0, 720p, 10bit).
        name = CODECS.replace(name, " ")
        val nums = LONE_NUMBER.findAll(name).map { it.groupValues[1] }.toList()
        return if (nums.isEmpty()) null else null to nums.last().toInt()
    }

    private fun sameEpisode(a: Pair<Int?, Int>?, b: Pair<Int?, Int>?) =
        a != null && b != null && a.second == b.second && (a.first == null || b.first == null || a.first == b.first)

    /** The candidate that belongs to [ja], or null if none or ambiguous. */
    fun best(ja: SubFile, candidates: List<SubFile>): SubFile? {
        if (candidates.isEmpty()) return null
        fun preferSameFolder(matches: List<SubFile>): SubFile? {
            if (matches.isEmpty()) return null
            val near = matches.filter { it.folder != null && it.folder == ja.folder }
            val pool = near.ifEmpty { matches }
            return if (pool.size == 1) pool[0] else null // ambiguous: don't guess
        }
        val key = baseKey(ja.name)
        preferSameFolder(candidates.filter { baseKey(it.name) == key })?.let { return it }
        val ep = episodeKey(ja.name)
        return preferSameFolder(candidates.filter { sameEpisode(ep, episodeKey(it.name)) })
    }

    /**
     * Map each Japanese subtitle to its translation, choosing from [candidates] (already known not
     * to be Japanese). [nearby] says, for "find automatically", which candidates are next to a
     * Japanese file; pass null when [candidates] were chosen explicitly.
     */
    fun pair(
        japanese: List<SubFile>,
        candidates: List<SubFile>,
        nearby: ((SubFile) -> List<SubFile>)? = null,
    ): Map<SubFile, SubFile?> {
        val result = LinkedHashMap<SubFile, SubFile?>()
        japanese.forEach { result[it] = null }
        if (japanese.isEmpty()) return result
        if (nearby != null) {
            val perFolder = japanese.groupingBy { it.folder }.eachCount()
            for (ja in japanese) {
                val near = nearby(ja)
                // One Japanese + one other subtitle in a folder (e.g. a movie): they belong together.
                result[ja] = if (ja.folder != null && perFolder[ja.folder] == 1 && near.size == 1) near[0] else best(ja, near)
            }
            return result
        }
        if (japanese.size == 1 && candidates.size == 1) return mapOf(japanese[0] to candidates[0])
        for (ja in japanese) result[ja] = best(ja, candidates)
        return result
    }
}
