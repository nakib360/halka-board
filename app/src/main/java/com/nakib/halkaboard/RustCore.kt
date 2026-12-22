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

    // Personal dictionary / next-word: all logic in Rust
    // (personal.rs); Kotlin only persists the serialized blob.
    @JvmStatic
    private external fun learnWord(input: String): String?

    @JvmStatic
    private external fun personalSuggest(prefix: String): String?

    @JvmStatic
    private external fun nextWords(prev: String): String?

    @JvmStatic
    private external fun dictLoad(data: String): String?

    @JvmStatic
    private external fun dictSerialize(input: String): String?

    @JvmStatic
    private external fun dictClear(input: String): String?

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

    fun learnWordSafe(prev: String, word: String) {
        if (loaded) runCatching { learnWord("$prev\t$word") }
    }

    fun personalSuggestSafe(prefix: String): List<String> =
        if (loaded) runCatching {
            personalSuggest(prefix)?.split('\n')?.filter { it.isNotEmpty() }
        }.getOrNull() ?: emptyList() else emptyList()

    fun nextWordsSafe(prev: String): List<String> =
        if (loaded) runCatching {
            nextWords(prev)?.split('\n')?.filter { it.isNotEmpty() }
        }.getOrNull() ?: emptyList() else emptyList()

    fun dictLoadSafe(data: String) {
        if (loaded) runCatching { dictLoad(data) }
    }

    fun dictSerializeSafe(): String =
        if (loaded) runCatching { dictSerialize("") }.getOrNull() ?: "" else ""

    fun dictClearSafe() {
        if (loaded) runCatching { dictClear("") }
    }

    // Undo delete: merge/cap/session logic in Rust (undo.rs).
    @JvmStatic
    private external fun undoPush(deleted: String): String?

    @JvmStatic
    private external fun undoTake(input: String): String?

    @JvmStatic
    private external fun undoClear(input: String): String?

    /** Push deleted text; returns true when undo is available. */
    fun undoPushSafe(deleted: String): Boolean =
        loaded && runCatching {
            undoPush("${System.currentTimeMillis()}\t$deleted") == "1"
        }.getOrDefault(false)

    fun undoTakeSafe(): String =
        if (loaded) runCatching { undoTake("") }.getOrNull() ?: "" else ""

    fun undoClearSafe() {
        if (loaded) runCatching { undoClear("") }
    }

    // Clipboard pin/expiry/order decisions in Rust (clip.rs);
    // only pin+timestamp metadata crosses, never clip text.
    @JvmStatic
    private external fun clipKeep(input: String): String?

    @JvmStatic
    private external fun clipCanPin(input: String): String?

    /** Indices to keep, in display order. Null = core unavailable
     *  (caller keeps everything rather than deleting blindly). */
    fun clipKeepSafe(meta: String, nowMs: Long, ttlHours: Int): List<Int>? =
        if (loaded) runCatching {
            clipKeep("$ttlHours\t$nowMs\t$meta")
                ?.split(',')?.filter { it.isNotEmpty() }?.map { it.toInt() }
        }.getOrNull() else null

    fun clipCanPinSafe(currentPins: Int): Boolean =
        !loaded || runCatching { clipCanPin(currentPins.toString()) == "1" }
            .getOrDefault(true)

    // Emoji search matching/ranking in Rust (emoji.rs); returns
    // indices into EmojiData's flattened grid.
    @JvmStatic
    private external fun emojiSearch(query: String): String?

    fun emojiSearchSafe(query: String): List<Int> =
        if (loaded) runCatching {
            emojiSearch(query)?.split(',')
                ?.filter { it.isNotEmpty() }?.map { it.toInt() }
        }.getOrNull() ?: emptyList() else emptyList()
}
