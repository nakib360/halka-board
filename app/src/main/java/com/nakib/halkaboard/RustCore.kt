package com.nakib.halkaboard

/** JNI bridge to the Rust core (Avro transliteration + suggestions). */
object RustCore {
    private var loaded = false

    init {
        try {
            System.loadLibrary("halkaboard_core")
            loaded = true
        } catch (e: UnsatisfiedLinkError) {
            loaded = false
        }
    }

    @JvmStatic
    private external fun transliterate(input: String): String

    @JvmStatic
    private external fun suggest(prefix: String): String

    @JvmStatic
    private external fun suggestBangla(roman: String): String

    @JvmStatic
    private external fun themeColors(index: Int): String

    @JvmStatic
    private external fun clampSetting(kind: Int, value: Int): Int

    fun transliterateSafe(input: String): String =
        if (loaded) runCatching { transliterate(input) }.getOrDefault(input) else input

    fun themeColorsSafe(index: Int): String =
        if (loaded) runCatching { themeColors(index) }.getOrDefault("") else ""

    fun clampSettingSafe(kind: Int, value: Int): Int =
        if (loaded) runCatching { clampSetting(kind, value) }.getOrDefault(value) else value

    fun suggestSafe(prefix: String): List<String> =
        if (loaded) runCatching {
            suggest(prefix).split('\n').filter { it.isNotEmpty() }
        }.getOrDefault(emptyList()) else emptyList()

    /** Bangla side suggestions for roman composing input (excludes the
     *  transliteration itself, which the IME shows in the center slot). */
    fun suggestBanglaSafe(roman: String): List<String> =
        if (loaded) runCatching {
            suggestBangla(roman).split('\n').filter { it.isNotEmpty() }
        }.getOrDefault(emptyList()) else emptyList()
}
