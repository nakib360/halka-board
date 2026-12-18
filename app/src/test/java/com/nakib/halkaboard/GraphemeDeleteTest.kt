package com.nakib.halkaboard

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for [GraphemeDelete]: one backspace must remove
 * exactly one grapheme cluster — never half a surrogate pair, a
 * dangling Bangla combining mark, or half a flag/family emoji.
 *
 * Plain JUnit 4 so Gradle discovers and runs every test:
 *   ./gradlew testDebugUnitTest
 */
class GraphemeDeleteTest {

    private fun expectDelete(input: String, expected: String) {
        assertEquals(
            "deleteLastGrapheme(${input.codePoints()})",
            expected,
            GraphemeDelete.deleteLastGrapheme(input)
        )
        // The UTF-16 length handed to deleteSurroundingText must be
        // exactly the removed cluster, no more, no less.
        val removed = input.length - GraphemeDelete.lastGraphemeStart(input)
        assertEquals(
            "cluster length for ${input.codePoints()}",
            input.length - expected.length,
            removed
        )
    }

    private fun String.codePoints(): String =
        codePoints().toArray().joinToString(" ") { "U+%04X".format(it) }

    @Test
    fun plainAsciiAndEmpty() {
        expectDelete("", "")
        expectDelete("A", "")
        expectDelete("hello", "hell")
        expectDelete("a ", "a")
        expectDelete("a\r\n", "a") // CR LF is one cluster
        expectDelete("a\n", "a")
        expectDelete("\n", "")
    }

    @Test
    fun banglaVowelSignsAndConjuncts() {
        expectDelete("বাংলা", "বাং")   // লা goes, বাং stays whole
        expectDelete("কি", "")          // ক + ি
        expectDelete("ক্ষ", "")         // ক + ্ + ষ
        expectDelete("ক্ক", "")         // ক + ্ + ক
        expectDelete("স্ত্রী", "")      // স + ্ + ত + ্ + র + ী
        expectDelete("আমি", "আ")        // মি goes
        expectDelete("ক্‌ষ", "ক্‌")      // ZWNJ blocks the conjunct: ষ alone
        expectDelete("ক্‍ষ", "")        // virama + ZWJ + ষ is one cluster
        expectDelete("ক", "")
        expectDelete("কেমন আছো", "কেমন আ") // ছো goes as one cluster
    }

    @Test
    fun emojiSequences() {
        expectDelete("😀", "")
        expectDelete("👨‍👩‍👧‍👦", "")   // ZWJ family sequence
        expectDelete("❤️", "")          // U+2764 U+FE0F
        expectDelete("👍🏽", "")          // skin tone modifier
        expectDelete("👍", "")
        expectDelete("👩🏽‍💻", "")       // skin tone + ZWJ profession
        expectDelete("🇧🇩", "")          // regional indicator pair
        expectDelete("🇧🇩🇮", "🇧🇩")      // lone third indicator alone
        expectDelete("a🇧", "a")         // lone indicator after ASCII
        expectDelete("1️⃣", "")          // keycap sequence
        expectDelete("hello😀😀", "hello😀")
    }

    @Test
    fun combiningMarksAndOtherScripts() {
        expectDelete("é", "")     // e + combining acute
        expectDelete("café", "caf")
        expectDelete("각", "") // Hangul jamo sequence
    }

    @Test
    fun mixedTextOnlyLastClusterGoes() {
        expectDelete("aকিb👍🏽", "aকিb")
        expectDelete("hello ক্ষ", "hello ")
        expectDelete("কি😀", "কি")
        expectDelete("test🇧🇩", "test")
        expectDelete("বাংলা!", "বাংলা")
    }
}
