package com.nakib.halkaboard

/** JNI bridge to the Rust core (Avro transliteration + suggestions). */
object RustCore {
    private var loaded = false

    init {
        try {
            System.loadLibrary("halkaboard_core")
            loaded = true
        } catch (e: Throwable) {
            // UnsatisfiedLinkError (missing/incompatible .so) or
            // SecurityException: fall back to no-core behavior below
            // instead of crashing the IME on first use.
            loaded = false
        }
    }

    // Native returns are nullable: the Rust side returns null when a
    // JNI allocation fails (exception pending) or the environment is
    // unusable, and Kotlin inserts no null check on native returns,
    // so declaring String here could smuggle a null into callers.
    @JvmStatic
    private external fun transliterate(input: String): String?

    @JvmStatic
    private external fun suggest(prefix: String): String?

    @JvmStatic
    private external fun suggestBangla(roman: String): String?

    @JvmStatic
    private external fun themeColors(index: Int): String?

    @JvmStatic
    private external fun clampSetting(kind: Int, value: Int): Int

    fun transliterateSafe(input: String): String =
        if (loaded) runCatching { transliterate(input) }.getOrNull() ?: input else input

    fun themeColorsSafe(index: Int): String =
        if (loaded) runCatching { themeColors(index) }.getOrNull() ?: "" else ""

    fun clampSettingSafe(kind: Int, value: Int): Int =
        if (loaded) runCatching { clampSetting(kind, value) }.getOrDefault(value) else value

    fun suggestSafe(prefix: String): List<String> =
        if (loaded) runCatching {
            suggest(prefix)?.split('\n')?.filter { it.isNotEmpty() }
        }.getOrNull() ?: emptyList() else emptyList()

    /** Bangla side suggestions for roman composing input (excludes the
     *  transliteration itself, which the IME shows in the center slot). */
    fun suggestBanglaSafe(roman: String): List<String> =
        if (loaded) runCatching {
            suggestBangla(roman)?.split('\n')?.filter { it.isNotEmpty() }
        }.getOrNull() ?: emptyList() else emptyList()
}
