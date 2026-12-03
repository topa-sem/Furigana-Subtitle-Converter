package io.github.topasem.furigana.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.LocaleList
import io.github.topasem.furigana.core.FontMetrics
import io.github.topasem.furigana.core.Placement
import io.github.topasem.furigana.core.RenderOptions
import io.github.topasem.furigana.core.cps
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

// Draw subtitles the way an ASS renderer will, for the live preview (furigana_ass/render.py).
//
// Uses the same font file, metrics and layout as the converter and draws each character at the
// exact position written to the .ass file, with libass-style shadow -> outline -> fill passes.

/** Parse "#RRGGBB" or "#RGB" into an opaque ARGB colour; white if it can't be read. */
fun parseColor(hex: String): Int {
    var h = hex.trim().removePrefix("#")
    if (h.length == 3) h = h.map { "$it$it" }.joinToString("")
    val rgb = h.take(6).toIntOrNull(16) ?: return 0xFFFFFFFF.toInt()
    return if (h.length == 6) (0xFF000000.toInt() or rgb) else 0xFFFFFFFF.toInt()
}

/** One font face for drawing: [metrics] place the characters, [typeface] draws them. */
class DrawFont(val metrics: FontMetrics, val typeface: Typeface, val fakeBold: Boolean)

private val typefaces = HashMap<Pair<String, Int>, Typeface>()

/** Typeface of a font file face; [fakeBold] when bold is wanted but the face isn't (as libass does). */
fun drawFont(metrics: FontMetrics, weight: Int, bold: Boolean): DrawFont? {
    val path = metrics.path ?: return null
    val tf = synchronized(typefaces) {
        typefaces.getOrPut(path to metrics.index) {
            runCatching { Typeface.Builder(File(path)).setTtcIndex(metrics.index).build() }.getOrNull()
                ?: return null
        }
    }
    return DrawFont(metrics, tf, bold && weight < 550)
}

private class Line(
    val cps: IntArray,
    val xs: DoubleArray, // pen position of each character
    val baseline: Double,
    val left: Double,
    val right: Double,
    val top: Double,
    val bottom: Double,
)

private class Style(val size: Double, val outline: Double, val shadow: Double, val color: String)

private fun style(o: RenderOptions, p: Placement): Style {
    if (p.kind == Placement.SECOND) return Style(o.secondSize * p.scale, o.outline * p.scale, o.shadow * p.scale, o.secondColor)
    val main = p.kind == Placement.MAIN
    val size = (if (main) o.fontSize else o.rubySize) * p.scale
    val outline = (if (main) o.outline else o.effectiveRubyOutline) * p.scale
    val shadow = (if (main) o.shadow else o.effectiveRubyShadow) * p.scale
    val color = if (main) o.primaryColor else (o.rubyColor ?: o.primaryColor)
    return Style(size, outline, shadow, color)
}

/**
 * Lines of a placement. main: \an1, (x, y) = bottom-left of the line box; ruby: \an2, (x, y) =
 * bottom-centre; second: \an8, (x, y) = top-centre of "\n"-separated lines, one box height apart.
 */
private fun lines(m: FontMetrics, p: Placement, size: Double): List<Line> {
    val k = m.scale(size)
    val rows = if (p.kind == Placement.SECOND) p.text.split("\n") else listOf(p.text)
    return rows.mapIndexed { i, row ->
        val pos = m.positions(row, size)
        val top: Double
        val bottom: Double
        val left: Double
        if (p.kind == Placement.SECOND) {
            top = p.y + i * size
            bottom = top + size
            left = p.x - pos.last() / 2
        } else {
            top = p.y - size
            bottom = p.y
            left = if (p.kind == Placement.MAIN) p.x else p.x - pos.last() / 2
        }
        val cps = row.cps()
        Line(cps, DoubleArray(cps.size) { left + pos[it] }, bottom - m.descent * k, left, left + pos.last(), top, bottom)
    }
}

/** Bounding box of all line boxes (with outline and shadow), in script pixels. */
fun textBounds(o: RenderOptions, main: FontMetrics, placements: List<Placement>, second: FontMetrics): RectF {
    val box = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    for (p in placements) {
        val s = style(o, p)
        val pad = s.outline + s.shadow
        for (l in lines(if (p.kind == Placement.SECOND) second else main, p, s.size)) {
            box.union((l.left - pad).toFloat(), (l.top - pad).toFloat(), (l.right + pad).toFloat(), (l.bottom + pad).toFloat())
        }
    }
    return if (box.left > box.right) RectF(0f, 0f, o.playResX.toFloat(), o.playResY.toFloat()) else box
}

/** A dark or light gradient, or [picture] cropped to fill the frame. */
fun makeBackground(width: Int, height: Int, mode: String, picture: Bitmap? = null): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    if (mode == "picture" && picture != null) {
        val k = max(width / picture.width.toFloat(), height / picture.height.toFloat())
        val w = picture.width * k
        val h = picture.height * k
        canvas.drawBitmap(picture, null, RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2),
            Paint(Paint.FILTER_BITMAP_FLAG))
        return bmp
    }
    val (top, bottom) = if (mode == "light") 0xFFECEEF0.toInt() to 0xFFBEC4CC.toInt() else 0xFF222C3A.toInt() to 0xFF4E5C6E.toInt()
    val paint = Paint().apply { shader = LinearGradient(0f, 0f, 0f, height.toFloat(), top, bottom, Shader.TileMode.CLAMP) }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    return bmp
}

/**
 * Draw [placements] on a copy of [background] (PlayResX x PlayResY, or a crop of it with
 * placements shifted to match). [scale] shrinks the result (for big whole-screen previews).
 */
fun renderFrame(
    o: RenderOptions,
    main: DrawFont,
    second: DrawFont,
    placements: List<Placement>,
    background: Bitmap,
    scale: Float = 1f,
): Bitmap {
    val w = max(1, (background.width * scale).toInt())
    val h = max(1, (background.height * scale).toInt())
    val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame)
    canvas.drawBitmap(background, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
    canvas.scale(scale, scale)
    val shadowAlpha = 255 - o.shadowAlpha

    fun paint(font: DrawFont, size: Double): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = font.typeface
        // libass scales a font so that its ascent + descent equal the font size.
        textSize = (size * font.metrics.upm / (font.metrics.ascent + font.metrics.descent)).toFloat()
        isFakeBoldText = font.fakeBold
        isSubpixelText = true
        hinting = Paint.HINTING_OFF
        textLocales = LocaleList(Locale.JAPANESE)
        strokeJoin = Paint.Join.ROUND
    }

    // Layer 0 (lines, English) is drawn before layer 1 (furigana), as in the .ass file.
    for (kind in listOf(Placement.SECOND, Placement.MAIN, Placement.RUBY)) {
        val group = placements.filter { it.kind == kind }
        if (group.isEmpty()) continue
        val font = if (kind == Placement.SECOND) second else main
        data class Glyph(val text: String, val x: Float, val y: Float, val paint: Paint, val s: Style)
        val glyphs = ArrayList<Glyph>()
        for (p in group) {
            val s = style(o, p)
            val pt = paint(font, s.size)
            for (l in lines(font.metrics, p, s.size)) {
                for ((j, cp) in l.cps.withIndex()) {
                    if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) continue
                    glyphs += Glyph(String(Character.toChars(cp)), l.xs[j].toFloat(), l.baseline.toFloat(), pt, s)
                }
            }
        }
        // Shadows of all glyphs as one layer, so overlapping shadows don't get darker.
        if (glyphs.any { it.s.shadow > 0 }) {
            canvas.saveLayerAlpha(null, shadowAlpha)
            for (g in glyphs) {
                if (g.s.shadow <= 0) continue
                g.paint.color = parseColor(o.shadowColor)
                g.paint.style = if (g.s.outline > 0) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
                g.paint.strokeWidth = (2 * g.s.outline).toFloat()
                canvas.drawText(g.text, g.x + g.s.shadow.toFloat(), g.y + g.s.shadow.toFloat(), g.paint)
            }
            canvas.restore()
        }
        for (g in glyphs) {
            if (g.s.outline <= 0) continue
            g.paint.color = parseColor(o.outlineColor)
            g.paint.style = Paint.Style.FILL_AND_STROKE
            g.paint.strokeWidth = (2 * g.s.outline).toFloat()
            canvas.drawText(g.text, g.x, g.y, g.paint)
        }
        for (g in glyphs) {
            g.paint.color = parseColor(g.s.color)
            g.paint.style = Paint.Style.FILL
            canvas.drawText(g.text, g.x, g.y, g.paint)
        }
    }
    return frame
}

/** Close-ups of each group of placements (English above Japanese), with a thin divider. */
fun renderCloseUps(o: RenderOptions, main: DrawFont, second: DrawFont, groups: List<List<Placement>>, background: Bitmap): Bitmap {
    val crops = groups.map { group ->
        val b = textBounds(o, main.metrics, group, second.metrics)
        val margin = o.fontSize * 0.4
        val l = max(0, (b.left - margin).toInt())
        val t = max(0, (b.top - margin).toInt())
        val r = max(l + 1, min(o.playResX, (b.right + margin).toInt()))
        val btm = max(t + 1, min(o.playResY, (b.bottom + margin).toInt()))
        val shifted = group.map { it.copy(x = it.x - l, y = it.y - t) }
        val bg = Bitmap.createBitmap(background, l, t, min(r, background.width) - l, min(btm, background.height) - t)
        renderFrame(o.copy(playResX = r - l, playResY = btm - t), main, second, shifted, bg)
    }
    if (crops.size == 1) return crops[0]
    val out = Bitmap.createBitmap(crops.maxOf { it.width }, crops.sumOf { it.height } + 6 * (crops.size - 1), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(0xFF1E1E1E.toInt())
    var y = 0f
    for (c in crops) {
        canvas.drawBitmap(c, ((out.width - c.width) / 2).toFloat(), y, null)
        y += c.height + 6
    }
    return out
}
