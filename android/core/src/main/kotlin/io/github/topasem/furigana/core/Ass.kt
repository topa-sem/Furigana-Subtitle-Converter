package io.github.topasem.furigana.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

// Advanced SubStation Alpha (.ass) output (furigana_ass/ass.py).

data class AssEvent(val startMs: Int, val endMs: Int, val placement: Placement)

fun assTime(ms: Int): String {
    val cs = maxOf(0, Math.rint(ms / 10.0).toInt())
    val h = cs / 360000
    var rem = cs % 360000
    val m = rem / 6000
    rem %= 6000
    val s = rem / 100
    val c = rem % 100
    return String.format(Locale.ROOT, "%d:%02d:%02d.%02d", h, m, s, c)
}

/** `#RRGGBB` -> `&HAABBGGRR`. */
fun assColor(hexRgb: String, alpha: Int = 0): String {
    var h = hexRgb.trim().trimStart('#')
    if (h.length == 3) h = h.map { "$it$it" }.joinToString("")
    require(h.length == 6) { "Colour must look like #RRGGBB, got '$hexRgb'" }
    val r = h.substring(0, 2)
    val g = h.substring(2, 4)
    val b = h.substring(4, 6)
    return String.format(Locale.ROOT, "&H%02X%s%s%s", alpha, b, g, r).uppercase(Locale.ROOT)
}

/** A number with at most two decimals and no trailing zeros, exactly as Python's f"{v:.2f}" rounds. */
fun num(v: Double): String {
    val s = BigDecimal(v).setScale(2, RoundingMode.HALF_EVEN).toPlainString().trimEnd('0').trimEnd('.')
    return if (s == "-0" || s.isEmpty()) "0" else s
}

fun buildAss(
    events: List<AssEvent>,
    opts: RenderOptions,
    title: String = "",
    comments: List<String> = emptyList(),
): String {
    val bold = if (opts.bold) "-1" else "0"
    val rubyColor = opts.rubyColor ?: opts.primaryColor
    val out = ArrayList<String>()
    out += "[Script Info]"
    out += comments.map { "; $it" }
    out += listOf(
        "Title: $title",
        "ScriptType: v4.00+",
        "WrapStyle: 2",
        "ScaledBorderAndShadow: yes",
        "Kerning: no",
        "YCbCr Matrix: None",
        "PlayResX: ${opts.playResX}",
        "PlayResY: ${opts.playResY}",
        "",
        "[V4+ Styles]",
        "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, " +
            "Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, " +
            "Alignment, MarginL, MarginR, MarginV, Encoding",
    )
    val common = "${assColor(opts.outlineColor)},${assColor(opts.shadowColor, opts.shadowAlpha)},$bold,0,0,0,100,100,0,0,1"
    out += "Style: Main,${opts.fontName},${num(opts.fontSize)},${assColor(opts.primaryColor)},&H000000FF," +
        "$common,${num(opts.outline)},${num(opts.shadow)},2,${opts.marginH},${opts.marginH},${opts.marginV},1"
    out += "Style: Ruby,${opts.fontName},${num(opts.rubySize)},${assColor(rubyColor)},&H000000FF," +
        "$common,${num(opts.effectiveRubyOutline)},${num(opts.effectiveRubyShadow)},2,0,0,0,1"
    if (events.any { it.placement.kind == Placement.SECOND }) {
        out += "Style: Second,${opts.secondFont.ifEmpty { opts.fontName }},${num(opts.secondSize)}," +
            "${assColor(opts.secondColor)},&H000000FF,$common,${num(opts.outline)},${num(opts.shadow)}," +
            "8,${opts.marginH},${opts.marginH},${opts.marginV},1"
    }
    out += listOf("", "[Events]", "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text")
    for (ev in events) {
        val p = ev.placement
        val scale = if (p.scale < 0.9999) "\\fscx${num(p.scale * 100)}\\fscy${num(p.scale * 100)}" else ""
        var text = p.text
        val layer: Int
        val style: String
        val tags: String
        when (p.kind) {
            Placement.MAIN -> {
                layer = 0; style = "Main"; tags = "\\an1\\pos(${num(p.x)},${num(p.y)})$scale"
            }
            Placement.SECOND -> {
                // Top-centre anchored; lines are pre-wrapped, the renderer stacks them one box-height apart.
                layer = 0; style = "Second"; tags = "\\an8\\pos(${num(p.x)},${num(p.y)})$scale"
                text = text.replace("\n", "\\N")
            }
            else -> {
                layer = 1; style = "Ruby"; tags = "\\an2\\pos(${num(p.x)},${num(p.y)})$scale"
            }
        }
        out += "Dialogue: $layer,${assTime(ev.startMs)},${assTime(ev.endMs)},$style,,0,0,0,,{$tags}$text"
    }
    return out.joinToString("\n") + "\n"
}
