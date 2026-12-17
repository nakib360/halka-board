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

    fun transliterateSafe(input: String): String =
        if (loaded) runCatching { transliterate(input) }.getOrDefault(input) else input

    fun suggestSafe(prefix: String): List<String> =
        if (loaded) runCatching {
            suggest(prefix).split('\n').filter { it.isNotEmpty() }
        }.getOrDefault(emptyList()) else emptyList()
}
