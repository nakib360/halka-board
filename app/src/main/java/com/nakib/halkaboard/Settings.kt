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
    // Clipboard history is opt-in: off on a fresh install. An existing
    // user's stored "clipboard_on" value is preserved by load() below
    // (the key's presence means a value was persisted for them).
    val clipboardOn: Boolean = false,
    val accentOverride: Int = 0, // 0 = theme accent
    // Language switching: false = EN/BN button on the bottom row
    // (default, the original habit; spacebar swipe moves the
    // cursor), true = Ridmik-style spacebar slide (no EN/BN button,
    // wider spacebar; spacebar swipe switches language instead of
    // moving the cursor).
    val langSwitchSlide: Boolean = false,
    val appBangla: Boolean = false, // app UI language: false = English (default), true = Bangla
    // GitHub Release update check: on by default, user can turn it
    // off in Settings -> Updates. When off, the app makes no network
    // requests at all.
    val updateCheckOn: Boolean = true,
    // Personal dictionary learning (on-device only, Rust core).
    val learnWordsOn: Boolean = true,
    // Clipboard auto-clear for unpinned items: 0 = never, else hours.
    val clipAutoClearHours: Int = 24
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

        // A stored value of the wrong type (corrupt prefs, a value
        // written by another version) makes getInt/getBoolean throw
        // ClassCastException. The IME loads settings on every open, so
        // one bad key would crash-loop the keyboard. Read each key
        // defensively: fall back to its default and delete the bad key
        // so the next load is clean (M9).
        private fun SharedPreferences.safeInt(
            key: String, default: Int, bad: MutableSet<String>
        ): Int = try {
            getInt(key, default)
        } catch (_: Exception) {
            bad.add(key); default
        }

        private fun SharedPreferences.safeBoolean(
            key: String, default: Boolean, bad: MutableSet<String>
        ): Boolean = try {
            getBoolean(key, default)
        } catch (_: Exception) {
            bad.add(key); default
        }

        private fun SharedPreferences.safeString(key: String): String? = try {
            getString(key, null)
        } catch (_: Exception) {
            null
        }

        fun load(context: Context): KbSettings {
            val p = try {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            } catch (_: Exception) {
                return KbSettings()
            }
            val bad = mutableSetOf<String>()
            fun clamp(kind: Int, v: Int) = RustCore.clampSettingSafe(kind, v)
            val loaded = KbSettings(
                themeIndex = clamp(7, p.safeInt("theme", 0, bad)),
                heightPct = clamp(0, p.safeInt("height_pct", 100, bad)),
                textPct = clamp(1, p.safeInt("text_pct", 100, bad)),
                bgAlphaPct = clamp(2, p.safeInt("bg_alpha", 100, bad)),
                keyAlphaPct = clamp(3, p.safeInt("key_alpha", 100, bad)),
                cornerDp = clamp(4, p.safeInt("corner_dp", 9, bad)),
                gapPct = clamp(5, p.safeInt("gap_pct", 100, bad)),
                vibrationMs = clamp(6, p.safeInt("vibration_ms", 8, bad)),
                vibrationOn = p.safeBoolean("vibration_on", true, bad),
                previewOn = p.safeBoolean("preview_on", true, bad),
                animationsOn = p.safeBoolean("animations_on", true, bad),
                suggestionBarOn = p.safeBoolean("suggestion_bar_on", true, bad),
                numberRowOn = p.safeBoolean("number_row_on", false, bad),
                autoNumberPadOn = p.safeBoolean("auto_number_pad_on", true, bad),
                doubleSpacePeriodOn = p.safeBoolean("double_space_period_on", true, bad),
                autoCapitalizeOn = p.safeBoolean("auto_capitalize_on", true, bad),
                toolbarOn = p.safeBoolean("toolbar_on", true, bad),
                // Migration: absent key (fresh install, or reset) means
                // clipboard history stays OFF until the user opts in;
                // a present key keeps the existing user's choice.
                clipboardOn = p.safeBoolean("clipboard_on", false, bad),
                accentOverride = p.safeInt("accent", 0, bad),
                // Absent key (fresh install / reset) = EN/BN button.
                langSwitchSlide = p.safeBoolean("lang_switch_slide", false, bad),
                // Absent key (fresh install) = English selected by
                // default; a saved choice is preserved.
                appBangla = p.safeBoolean("app_bangla", false, bad),
                updateCheckOn = p.safeBoolean("update_check_on", true, bad),
                learnWordsOn = p.safeBoolean("learn_words_on", true, bad),
                clipAutoClearHours = p.safeInt("clip_auto_clear_hours", 24, bad)
                    .let { if (it == 0 || it == 1 || it == 24) it else 24 }
            )
            if (bad.isNotEmpty()) {
                try {
                    val e = p.edit()
                    for (key in bad) e.remove(key)
                    e.apply()
                } catch (_: Exception) { /* defaults already returned */ }
            }
            return loaded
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
                .putBoolean("lang_switch_slide", s.langSwitchSlide)
                .putBoolean("app_bangla", s.appBangla)
                .putBoolean("update_check_on", s.updateCheckOn)
                .putBoolean("learn_words_on", s.learnWordsOn)
                .putInt("clip_auto_clear_hours", s.clipAutoClearHours)
                .apply()
        }

        /**
         * Delete the stored clipboard history (content is never read
         * or logged here). Called when the user turns clipboard
         * history off or taps "clear history" in settings.
         */
        fun clearClipHistory(context: Context) {
            try {
                val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (p.contains("clip_history"))
                    p.edit().remove("clip_history").apply()
            } catch (_: Exception) { /* prefs unavailable: nothing to clear */ }
        }

        fun reset(context: Context) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // Wrong-typed values are dropped, not preserved or crashed on.
            val recent = p.safeString("recent_emoji")
            val learned = p.safeString("personal_dict")
            val bangla = try { p.getBoolean("app_bangla", false) } catch (_: Exception) { false }
            // Clipboard history is NOT preserved across a reset: reset
            // returns clipboard history to its opt-in default (off),
            // so the stored copies go with it. The language-switch
            // choice likewise returns to its default (EN/BN button);
            // only the app UI language above survives a reset.
            p.edit().clear().apply()
            val e = p.edit()
            if (recent != null) e.putString("recent_emoji", recent)
            if (learned != null) e.putString("personal_dict", learned)
            e.putBoolean("app_bangla", bangla)
            e.apply()
        }
    }
}

/** Theme colors from Rust: [bg, key, press, special, accent, popup, text, muted] */
class KbTheme(colors: IntArray, val glass: Boolean = false) {
    val bg = colors[0]; val key = colors[1]; val press = colors[2]
    val special = colors[3]; val accent = colors[4]; val popup = colors[5]
    val text = colors[6]; val muted = colors[7]

    companion object {
        private val FALLBACK = intArrayOf(
            0xFF101114.toInt(), 0xFF2B2D33.toInt(), 0xFF454A55.toInt(),
            0xFF1D1F24.toInt(), 0xFFF5A623.toInt(), 0xFF3A3E47.toInt(),
            0xFFF2F4F7.toInt(), 0xFF9AA3B2.toInt()
        )

        // Single-entry cache: the settings preview and accent dots
        // redraw on every slider tick, and each uncached load is a
        // JNI call + CSV split + list allocation. One retained theme
        // (8 ints) is negligible; the IME only ever uses one at a time.
        private var cachedIndex = Int.MIN_VALUE
        private var cachedTheme: KbTheme? = null

        fun load(index: Int): KbTheme {
            cachedTheme?.let { if (index == cachedIndex) return it }
            val csv = RustCore.themeColorsSafe(index)
            val parsed = csv.split(',').mapNotNull {
                runCatching { it.toLong(16).toInt() }.getOrNull()
            }
            val theme = KbTheme(
                if (parsed.size == 8) parsed.toIntArray() else FALLBACK,
                glass = index == KbSettings.THEME_NAMES.lastIndex)
            cachedIndex = index
            cachedTheme = theme
            return theme
        }
    }
}

fun withAlpha(color: Int, alphaPct: Int): Int {
    val a = (Color.alpha(color) * alphaPct / 100).coerceIn(0, 255)
    return (a shl 24) or (color and 0x00FFFFFF)
}
