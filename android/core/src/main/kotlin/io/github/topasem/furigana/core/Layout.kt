package io.github.topasem.furigana.core

// Position subtitle lines and their furigana in ASS script coordinates (furigana_ass/layout.py).
//
// Every subtitle line becomes one {\an1\pos(x,y)} event (bottom-left anchored, so glyph origins
// are exactly where we computed them) and every furigana becomes an {\an2\pos(x,y)} event centred
// over its kanji. All coordinates are in PlayResX x PlayResY script pixels.
//
// The arithmetic follows the Python code operation for operation, so both produce the same
// numbers in the .ass file.

data class RenderOptions(
    val playResX: Int = 1920,
    val playResY: Int = 1080,
    val fontName: String = "",
    val fontFile: String? = null, // explicit font file for measuring (else looked up by name)
    val fontIndex: Int = 0, // face index inside a .ttc collection
    val bold: Boolean = true,
    val fontSize: Double = 64.0, // main text Fontsize (script pixels)
    val rubyRatio: Double = 0.5, // furigana size relative to the main text
    val marginV: Int = 40, // bottom (or top) margin
    val marginH: Int = 60, // left/right margin
    val rubyGap: Double = 0.05, // gap between kanji and furigana, x fontSize
    val lineGap: Double = 0.10, // gap between a line and the furigana of the line below, x fontSize
    val primaryColor: String = "#FFFFFF",
    val rubyColor: String? = null, // null: same as primaryColor
    val outlineColor: String = "#000000",
    val shadowColor: String = "#000000",
    val shadowAlpha: Int = 0x80, // 0 = opaque, 255 = invisible
    val outline: Double = 3.5,
    val shadow: Double = 1.5,
    val rubyOutline: Double? = null, // null: scaled from outline
    val rubyShadow: Double? = null, // null: scaled from shadow
    // Second subtitle track (e.g. English), shown at the top of the screen.
    val secondFont: String = "", // "" = same font as the Japanese text
    val secondFontFile: String? = null,
    val secondFontIndex: Int = 0,
    val secondSize: Double = 52.0,
    val secondColor: String = "#FFFFFF",
) {
    /** Copy of these options (sizes given for a 1080-line frame) scaled for a width x height script. */
    fun atResolution(width: Int, height: Int): RenderOptions {
        val k = height / 1080.0
        return copy(
            playResX = width,
            playResY = height,
            fontSize = pyRound2(fontSize * k),
            secondSize = pyRound2(secondSize * k),
            marginV = pyRound(marginV * k),
            marginH = pyRound(marginH * k),
            outline = pyRound2(outline * k),
            shadow = pyRound2(shadow * k),
            rubyOutline = rubyOutline?.let { pyRound2(it * k) },
            rubyShadow = rubyShadow?.let { pyRound2(it * k) },
        )
    }

    val rubySize: Double get() = fontSize * rubyRatio

    val effectiveRubyOutline: Double
        get() = rubyOutline ?: if (outline != 0.0) pyRound2(maxOf(1.0, outline * maxOf(rubyRatio, 0.55))) else 0.0

    val effectiveRubyShadow: Double
        get() = rubyShadow ?: pyRound2(shadow * maxOf(rubyRatio, 0.6))
}

data class Placement(
    val kind: String, // MAIN, RUBY, or SECOND (top track; text lines joined with "\n", y = top)
    val text: String,
    val x: Double,
    val y: Double,
    val scale: Double = 1.0, // extra \fscx/\fscy factor (used to shrink over-long lines)
) {
    companion object {
        const val MAIN = "main"
        const val RUBY = "ruby"
        const val SECOND = "second"
    }
}

class CueLayout(
    val placements: MutableList<Placement> = ArrayList(),
    val top: Double = 0.0, // visual extent, used to avoid overlapping simultaneous cues
    val bottom: Double = 0.0,
)

/** A (top, bottom) span of the screen another subtitle occupies. */
typealias Span = Pair<Double, Double>

private class Cluster(val idx: MutableList<Int>, var width: Double, var sum: Double, var left: Double)

/**
 * Move intervals (centre, width), given in left-to-right order, so none overlap.
 *
 * Overlapping neighbours are merged into clusters laid out edge to edge, each cluster placed
 * where it best matches its members' desired positions (least squares), then clamped to [lo, hi].
 */
fun spread(items: List<Pair<Double, Double>>, lo: Double, hi: Double, gap: Double): List<Double> {
    val clusters = ArrayList<Cluster>()
    for ((i, item) in items.withIndex()) {
        val (centre, width) = item
        clusters.add(Cluster(mutableListOf(i), width, centre - width / 2, centre - width / 2))
        while (clusters.size > 1) {
            val a = clusters[clusters.size - 2]
            val b = clusters[clusters.size - 1]
            if (a.left + a.width + gap <= b.left + 1e-6) break
            val shift = a.width + gap
            a.sum += b.sum - shift * b.idx.size
            a.idx += b.idx
            a.width += gap + b.width
            a.left = a.sum / a.idx.size
            clusters.removeAt(clusters.size - 1)
        }
    }
    val centres = DoubleArray(items.size)
    for (cl in clusters) {
        var left = maxOf(lo, minOf(cl.left, hi - cl.width))
        for (j in cl.idx) {
            val w = items[j].second
            centres[j] = left + w / 2
            left += w + gap
        }
    }
    return centres.toList()
}

/** How far to move [top, bottom] so it doesn't overlap any (top, bottom) in [avoid]. */
private fun avoidShift(top: Double, bottom: Double, avoid: List<Span>, gap: Double, downward: Boolean): Double {
    var dy = 0.0
    repeat(64) {
        val hits = avoid.filter { (t, b) -> t < bottom + dy + gap && b > top + dy - gap }
        if (hits.isEmpty()) return dy
        dy = if (downward) hits.maxOf { it.second } + gap - top else hits.minOf { it.first } - gap - bottom
    }
    return dy
}

private val WHITESPACE = uRegex("\\s+")

/**
 * Break [text] into lines no wider than [maxWidth], as evenly long as possible.
 *
 * Words are split at spaces; text without spaces (e.g. Chinese) is split between characters.
 */
fun wrapText(m: FontMetrics, text: String, size: Double, maxWidth: Double): List<String> {
    if (m.width(text, size) <= maxWidth) return listOf(text)
    val spaced = ' ' in text.trim()
    val words = if (spaced) text.split(WHITESPACE).filter { it.isNotEmpty() }
    else text.cps().map { String(Character.toChars(it)) }
    val joiner = if (spaced) " " else ""
    if (words.size < 2) return listOf(text)
    val widths = words.map { m.width(it, size) }
    val space = if (joiner.isNotEmpty()) m.width(joiner, size) else 0.0

    fun greedy(limit: Double): List<List<String>> {
        val lines = ArrayList<List<String>>()
        var cur = ArrayList<String>()
        var curW = 0.0
        for ((w, ww) in words.zip(widths)) {
            val grown = if (cur.isEmpty()) ww else curW + space + ww
            if (cur.isNotEmpty() && grown > limit) {
                lines.add(cur)
                cur = arrayListOf(w)
                curW = ww
            } else {
                cur.add(w)
                curW = grown
            }
        }
        lines.add(cur)
        return lines
    }

    val count = greedy(maxWidth).size
    var lo = widths.max()
    var hi = maxWidth // narrowest width that still needs only `count` lines
    repeat(24) {
        val mid = (lo + hi) / 2
        if (greedy(mid).size <= count) hi = mid else lo = mid
    }
    return greedy(hi).map { it.joinToString(joiner) }
}

class Layouter(
    val opts: RenderOptions,
    val main: FontMetrics,
    val ruby: FontMetrics,
    second: FontMetrics? = null,
) {
    val second: FontMetrics = second ?: main

    /** Lay out a cue of the second (e.g. English) track at the top of the screen. */
    fun layoutSecond(lines: List<String>, avoid: List<Span> = emptyList()): CueLayout {
        val o = opts
        val m = second
        val maxW = (o.playResX - 2 * o.marginH).toDouble()
        val wrapped = lines.flatMap { wrapText(m, it, o.secondSize, maxW) }
        if (wrapped.isEmpty()) return CueLayout()
        val widest = wrapped.maxOf { m.width(it, o.secondSize) }
        val s = if (widest > 0) minOf(1.0, maxW / widest) else 1.0 // a single over-long word
        val top = o.marginV.toDouble()
        val bottom = top + wrapped.size * o.secondSize * s
        val dy = avoidShift(top, bottom, avoid, o.lineGap * o.fontSize, downward = true)
        return CueLayout(
            mutableListOf(Placement(Placement.SECOND, wrapped.joinToString("\n"), o.playResX / 2.0, top + dy, s)),
            top + dy, bottom + dy,
        )
    }

    private class Vertical(val rubyY: Double, val top: Double, val bottom: Double, val pitch: Double, val gap: Double)

    /** Vertical offsets relative to the bottom of a line's main text box (y grows downward). */
    private fun vertical(s: Double): Vertical {
        val o = opts
        val m = main
        val r = ruby
        val sizeM = o.fontSize * s
        val sizeR = sizeM * o.rubyRatio
        val km = m.scale(sizeM)
        val kr = r.scale(sizeR)
        val kanjiInkTop = -sizeM + (m.ascent - m.kanjiTop) * km
        val mainInkBottom = -(m.descent + m.kanjiBottom) * km
        val rubyInkBottom = kanjiInkTop - o.rubyGap * sizeM
        val rubyBaseline = rubyInkBottom + r.kanaBottom * kr
        val rubyBoxBottom = rubyBaseline + r.descent * kr
        val rubyInkTop = rubyBaseline - r.kanaTop * kr
        return Vertical(
            rubyY = rubyBoxBottom,
            top = rubyInkTop,
            bottom = mainInkBottom,
            pitch = mainInkBottom - rubyInkTop + o.lineGap * sizeM,
            gap = o.lineGap * sizeM,
        )
    }

    fun layoutCue(lines: List<List<Segment>>, alignment: Int = 2, avoid: List<Span> = emptyList()): CueLayout {
        val o = opts
        if (lines.isEmpty()) return CueLayout()
        val texts = lines.map { segs -> segs.joinToString("") { it.text } }

        // Shrink the whole cue if its longest line would not fit on screen.
        val maxW = o.playResX - 2 * o.marginH
        val widest = texts.maxOf { main.width(it, o.fontSize) }
        val s = if (widest > 0) minOf(1.0, maxW / widest) else 1.0
        val sizeM = o.fontSize * s
        val sizeR = o.rubySize * s
        val v = vertical(s)

        val n = lines.size
        val valign = when (alignment) {
            7, 8, 9 -> "top"
            4, 5, 6 -> "middle"
            else -> "bottom"
        }
        val halign = when (alignment) {
            1, 4, 7 -> "left"
            3, 6, 9 -> "right"
            else -> "center"
        }
        val firstY = when (valign) {
            "bottom" -> o.playResY - o.marginV - (n - 1) * v.pitch
            "top" -> o.marginV - v.top
            else -> {
                val block = (n - 1) * v.pitch + v.bottom - v.top
                (o.playResY - block) / 2 - v.top
            }
        }
        val ys = (0 until n).map { firstY + it * v.pitch }
        val top = ys.first() + v.top
        val bottom = ys.last() + v.bottom

        // Move out of the way of other subtitles that are on screen at the same time.
        val dy = avoidShift(top, bottom, avoid, v.gap, downward = valign == "top")

        val layout = CueLayout(top = top + dy, bottom = bottom + dy)
        for ((k, segs) in lines.withIndex()) {
            val text = texts[k]
            val y = ys[k] + dy
            val pos = main.positions(text, sizeM)
            val width = pos.last()
            val left = when (halign) {
                "left" -> o.marginH.toDouble()
                "right" -> o.playResX - o.marginH - width
                else -> (o.playResX - width) / 2
            }
            layout.placements.add(Placement(Placement.MAIN, text, left, y, s))

            val rubies = ArrayList<Triple<String, Double, Double>>()
            var i = 0
            for (seg in segs) {
                val j = i + seg.text.cpLen()
                if (!seg.ruby.isNullOrEmpty()) {
                    val centre = left + (pos[i] + pos[j]) / 2
                    rubies.add(Triple(seg.ruby, centre, ruby.width(seg.ruby, sizeR)))
                }
                i = j
            }
            if (rubies.isNotEmpty()) {
                // Keep neighbouring furigana from running together (a quarter of a kana apart).
                val centres = spread(rubies.map { it.second to it.third }, 2.0, o.playResX - 2.0, 0.25 * sizeR)
                for ((r, cx) in rubies.zip(centres)) {
                    layout.placements.add(Placement(Placement.RUBY, r.first, cx, y + v.rubyY, s))
                }
            }
        }
        return layout
    }
}
