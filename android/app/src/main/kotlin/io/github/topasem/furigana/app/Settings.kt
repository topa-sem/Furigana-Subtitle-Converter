package io.github.topasem.furigana.app

import android.content.Context
import io.github.topasem.furigana.core.RenderOptions
import org.json.JSONObject

const val SAMPLE_TEXT = "今日は一人で東京へ行った。\n日本語を勉強しています。"
const val EN_SAMPLE_TEXT = "I went to Tokyo by myself today."
val RESOLUTIONS = listOf("1920x1080", "1280x720", "3840x2160", "1440x1080", "1280x960", "640x480")

private val DEFAULTS = RenderOptions()

/** Everything the user can set; kept between runs (the desktop app's settings.json). */
data class AppSettings(
    val font: String = "", // "" = the default Japanese font
    val bold: Boolean = DEFAULTS.bold,
    val size: Double = DEFAULTS.fontSize,
    val rubyPercent: Int = (DEFAULTS.rubyRatio * 100).toInt(),
    val resolution: String = "1920x1080",
    val outline: Double = DEFAULTS.outline,
    val shadow: Double = DEFAULTS.shadow,
    val color: String = DEFAULTS.primaryColor,
    val rubyColor: String = DEFAULTS.primaryColor,
    val outlineColor: String = DEFAULTS.outlineColor,
    val katakana: Boolean = false,
    val userDict: String = "", // word<TAB>reading lines
    // English (second) subtitles at the top of the screen
    val enOn: Boolean = false,
    val enMode: String = "auto", // "auto": next to each Japanese file; "chosen": enUri
    val enUri: String = "", // a subtitle file, or a folder of them
    val enIsFolder: Boolean = false,
    val enName: String = "",
    val enFont: String = "", // "" = same as the Japanese text
    val enSize: Double = DEFAULTS.secondSize,
    val enColor: String = DEFAULTS.secondColor,
    // Output
    val outMode: String = "same", // "same": next to each .srt; "folder": outTree
    val outTree: String = "",
    val outName: String = "",
    // Preview
    val sample: String = SAMPLE_TEXT,
    val enSample: String = EN_SAMPLE_TEXT,
    val previewView: String = "closeup", // or "screen"
    val previewBg: String = "dark", // "dark", "light" or "picture"
    val bgImage: String = "",
) {
    /** (width, height) of [resolution], or null if it isn't valid. */
    fun resolutionSize(): Pair<Int, Int>? {
        val parts = resolution.lowercase().replace("×", "x").split("x").map { it.trim().toIntOrNull() }
        if (parts.size != 2 || parts.any { it == null }) return null
        val (w, h) = parts.map { it!! }
        return if (w in 16..16384 && h in 16..16384) w to h else null
    }

    /** Converter options for these settings, with [fontName] already resolved. */
    fun renderOptions(fontName: String): RenderOptions? {
        val (w, h) = resolutionSize() ?: return null
        return RenderOptions(
            fontName = fontName, bold = bold, fontSize = size, rubyRatio = rubyPercent / 100.0,
            outline = outline, shadow = shadow, primaryColor = color, rubyColor = rubyColor,
            outlineColor = outlineColor, secondFont = enFont, secondSize = enSize, secondColor = enColor,
        ).atResolution(w, h)
    }

    fun toJson(): String = JSONObject().apply {
        put("font", font); put("bold", bold); put("size", size); put("ruby_percent", rubyPercent)
        put("resolution", resolution); put("outline", outline); put("shadow", shadow)
        put("color", color); put("ruby_color", rubyColor); put("outline_color", outlineColor)
        put("katakana", katakana); put("user_dict", userDict)
        put("en_on", enOn); put("en_mode", enMode); put("en_uri", enUri); put("en_is_folder", enIsFolder); put("en_name", enName)
        put("en_font", enFont); put("en_size", enSize); put("en_color", enColor)
        put("out_mode", outMode); put("out_tree", outTree); put("out_name", outName)
        put("sample", sample); put("en_sample", enSample)
        put("preview_view", previewView); put("preview_bg", previewBg); put("bg_image", bgImage)
    }.toString()

    companion object {
        private const val PREFS = "settings"
        private const val KEY = "json"

        fun fromJson(text: String): AppSettings {
            val j = JSONObject(text)
            val d = AppSettings()
            return AppSettings(
                font = j.optString("font", d.font), bold = j.optBoolean("bold", d.bold),
                size = j.optDouble("size", d.size), rubyPercent = j.optInt("ruby_percent", d.rubyPercent),
                resolution = j.optString("resolution", d.resolution), outline = j.optDouble("outline", d.outline),
                shadow = j.optDouble("shadow", d.shadow), color = j.optString("color", d.color),
                rubyColor = j.optString("ruby_color", d.rubyColor),
                outlineColor = j.optString("outline_color", d.outlineColor),
                katakana = j.optBoolean("katakana", d.katakana), userDict = j.optString("user_dict", d.userDict),
                enOn = j.optBoolean("en_on", d.enOn), enMode = j.optString("en_mode", d.enMode),
                enUri = j.optString("en_uri", d.enUri), enIsFolder = j.optBoolean("en_is_folder", d.enIsFolder),
                enName = j.optString("en_name", d.enName),
                enFont = j.optString("en_font", d.enFont), enSize = j.optDouble("en_size", d.enSize),
                enColor = j.optString("en_color", d.enColor), outMode = j.optString("out_mode", d.outMode),
                outTree = j.optString("out_tree", d.outTree), outName = j.optString("out_name", d.outName),
                sample = j.optString("sample", d.sample), enSample = j.optString("en_sample", d.enSample),
                previewView = j.optString("preview_view", d.previewView),
                previewBg = j.optString("preview_bg", d.previewBg), bgImage = j.optString("bg_image", d.bgImage),
            )
        }

        fun load(context: Context): AppSettings {
            val text = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
                ?: return AppSettings()
            return runCatching { fromJson(text) }.getOrDefault(AppSettings())
        }

        fun save(context: Context, settings: AppSettings) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, settings.toJson()).apply()
        }
    }
}
