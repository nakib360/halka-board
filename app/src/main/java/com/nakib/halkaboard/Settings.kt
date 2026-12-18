package com.nakib.halkaboard

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color

/**
 * Keyboard settings + themes. Ranges/defaults are validated by the
 * Rust core (clampSetting) and theme colors come from Rust too, so
 * the app UI and the IME always agree. Kotlin only persists and draws.
 */
data class KbSettings(
    val themeIndex: Int = 0,
    val heightPct: Int = 100,
    val textPct: Int = 100,
    val bgAlphaPct: Int = 100,
    val keyAlphaPct: Int = 100,
    val cornerDp: Int = 9,
    val gapPct: Int = 100,
    val vibrationMs: Int = 8,
    val vibrationOn: Boolean = true,
    val previewOn: Boolean = true,
    val animationsOn: Boolean = true,
    val suggestionBarOn: Boolean = true,
    val numberRowOn: Boolean = false,
    val autoNumberPadOn: Boolean = true,
    val doubleSpacePeriodOn: Boolean = true,
    val autoCapitalizeOn: Boolean = true,
    val toolbarOn: Boolean = true,
    val clipboardOn: Boolean = true,
    val accentOverride: Int = 0 // 0 = theme accent
) {
    companion object {
        const val PREFS = "halka"
        val THEME_NAMES = arrayOf(
            "Midnight", "AMOLED", "Indigo Night", "Teal Ocean",
            "Sunset", "Light Clean", "Glass"
        )
        val ACCENTS = intArrayOf(
            0, // theme default
            0xFFF5A623.toInt(), 0xFF8B7CFF.toInt(), 0xFF2DD4BF.toInt(),
            0xFFFF8A5C.toInt(), 0xFFFF5C8A.toInt(), 0xFF4DA3FF.toInt()
        )

        fun load(context: Context): KbSettings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            fun clamp(kind: Int, v: Int) = RustCore.clampSettingSafe(kind, v)
            return KbSettings(
                themeIndex = clamp(7, p.getInt("theme", 0)),
                heightPct = clamp(0, p.getInt("height_pct", 100)),
                textPct = clamp(1, p.getInt("text_pct", 100)),
                bgAlphaPct = clamp(2, p.getInt("bg_alpha", 100)),
                keyAlphaPct = clamp(3, p.getInt("key_alpha", 100)),
                cornerDp = clamp(4, p.getInt("corner_dp", 9)),
                gapPct = clamp(5, p.getInt("gap_pct", 100)),
                vibrationMs = clamp(6, p.getInt("vibration_ms", 8)),
                vibrationOn = p.getBoolean("vibration_on", true),
                previewOn = p.getBoolean("preview_on", true),
                animationsOn = p.getBoolean("animations_on", true),
                suggestionBarOn = p.getBoolean("suggestion_bar_on", true),
                numberRowOn = p.getBoolean("number_row_on", false),
                autoNumberPadOn = p.getBoolean("auto_number_pad_on", true),
                doubleSpacePeriodOn = p.getBoolean("double_space_period_on", true),
                autoCapitalizeOn = p.getBoolean("auto_capitalize_on", true),
                toolbarOn = p.getBoolean("toolbar_on", true),
                clipboardOn = p.getBoolean("clipboard_on", true),
                accentOverride = p.getInt("accent", 0)
            )
        }

        fun save(context: Context, s: KbSettings) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("theme", s.themeIndex)
                .putInt("height_pct", s.heightPct)
                .putInt("text_pct", s.textPct)
                .putInt("bg_alpha", s.bgAlphaPct)
                .putInt("key_alpha", s.keyAlphaPct)
                .putInt("corner_dp", s.cornerDp)
                .putInt("gap_pct", s.gapPct)
                .putInt("vibration_ms", s.vibrationMs)
                .putBoolean("vibration_on", s.vibrationOn)
                .putBoolean("preview_on", s.previewOn)
                .putBoolean("animations_on", s.animationsOn)
                .putBoolean("suggestion_bar_on", s.suggestionBarOn)
                .putBoolean("number_row_on", s.numberRowOn)
                .putBoolean("auto_number_pad_on", s.autoNumberPadOn)
                .putBoolean("double_space_period_on", s.doubleSpacePeriodOn)
                .putBoolean("auto_capitalize_on", s.autoCapitalizeOn)
                .putBoolean("toolbar_on", s.toolbarOn)
                .putBoolean("clipboard_on", s.clipboardOn)
                .putInt("accent", s.accentOverride)
                .apply()
        }

        fun reset(context: Context) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val recent = p.getString("recent_emoji", null)
            val clips = p.getString("clip_history", null)
            p.edit().clear().apply()
            val e = p.edit()
            if (recent != null) e.putString("recent_emoji", recent)
            if (clips != null) e.putString("clip_history", clips)
            e.apply()
        }
    }
}

/** Theme colors from Rust: [bg, key, press, special, accent, popup, text, muted] */
class KbTheme(colors: IntArray) {
    val bg = colors[0]; val key = colors[1]; val press = colors[2]
    val special = colors[3]; val accent = colors[4]; val popup = colors[5]
    val text = colors[6]; val muted = colors[7]

    companion object {
        private val FALLBACK = intArrayOf(
            0xFF101114.toInt(), 0xFF2B2D33.toInt(), 0xFF454A55.toInt(),
            0xFF1D1F24.toInt(), 0xFFF5A623.toInt(), 0xFF3A3E47.toInt(),
            0xFFF2F4F7.toInt(), 0xFF9AA3B2.toInt()
        )

        fun load(index: Int): KbTheme {
            val csv = RustCore.themeColorsSafe(index)
            val parsed = csv.split(',').mapNotNull {
                runCatching { it.toLong(16).toInt() }.getOrNull()
            }
            return KbTheme(if (parsed.size == 8) parsed.toIntArray() else FALLBACK)
        }
    }
}

fun withAlpha(color: Int, alphaPct: Int): Int {
    val a = (Color.alpha(color) * alphaPct / 100).coerceIn(0, 255)
    return (a shl 24) or (color and 0x00FFFFFF)
}
