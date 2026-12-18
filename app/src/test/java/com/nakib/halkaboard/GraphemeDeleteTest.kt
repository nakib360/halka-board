package com.nakib.halkaboard

/**
 * Regression tests for [GraphemeDelete]: one backspace must remove
 * exactly one grapheme cluster — never half a surrogate pair, a
 * dangling Bangla combining mark, or half a flag/family emoji.
 *
 * Deliberately dependency-free (no JUnit in this project's build):
 * run the checks with any Kotlin/JVM runner via [main], e.g.
 *   kotlinc HalkaImeService.kt GraphemeDeleteTest.kt -include-runtime -d /tmp/t.jar
 * (the Android types in HalkaImeService.kt mean the practical route
 * is extracting GraphemeDelete, or adding a JUnit testImplementation
 * and annotating a wrapper). Each check throws on failure.
 */
object GraphemeDeleteTest {

    private var checks = 0

    private fun expectDelete(input: String, expected: String) {
        checks++
        val actual = GraphemeDelete.deleteLastGrapheme(input)
        check(actual == expected) {
            "deleteLastGrapheme(${input.codePoints()}) = " +
                "${actual.codePoints()}, expected ${expected.codePoints()}"
        }
        // The UTF-16 length handed to deleteSurroundingText must be
        // exactly the removed cluster, no more, no less.
        checks++
        val removed = input.length - GraphemeDelete.lastGraphemeStart(input)
        check(removed == input.length - expected.length) {
            "cluster length for ${input.codePoints()}: $removed"
        }
    }

    private fun String.codePoints(): String =
        codePoints().toArray().joinToString(" ") { "U+%04X".format(it) }

    @JvmStatic
    @org.junit.Test
    fun graphemeBackspace() = main(emptyArray())

    fun main(args: Array<String>) {
        // Plain ASCII / empty
        expectDelete("", "")
        expectDelete("A", "")
        expectDelete("hello", "hell")
        expectDelete("a ", "a")
        expectDelete("a\r\n", "a") // CR LF is one cluster

        // Bangla: vowel signs and conjuncts are one cluster
        expectDelete("বাংলা", "বাং")   // লা goes, বাং stays whole
        expectDelete("কি", "")          // ক + ি
        expectDelete("ক্ষ", "")         // ক + ্ + ষ
        expectDelete("ক্ক", "")         // ক + ্ + ক
        expectDelete("স্ত্রী", "")      // স + ্ + ত + ্ + র + ী
        expectDelete("আমি", "আ")        // মি goes
        expectDelete("ক্‌ষ", "ক্‌")      // ZWNJ blocks the conjunct: ষ alone
        expectDelete("ক্‍ষ", "")        // virama + ZWJ + ষ is one cluster

        // Emoji: surrogate pairs, modifiers, selectors, ZWJ, flags
        expectDelete("😀", "")
        expectDelete("👨‍👩‍👧‍👦", "")   // ZWJ family sequence
        expectDelete("❤️", "")          // U+2764 U+FE0F
        expectDelete("👍🏽", "")          // skin tone modifier
        expectDelete("👩🏽‍💻", "")       // skin tone + ZWJ profession
        expectDelete("🇧🇩", "")          // regional indicator pair
        expectDelete("🇧🇩🇮", "🇧🇩")      // lone third indicator alone
        expectDelete("1️⃣", "")          // keycap sequence

        // Mixed text: only the last cluster goes
        expectDelete("aকিb👍🏽", "aকিb")
        expectDelete("hello ক্ষ", "hello ")
        expectDelete("কি😀", "কি")
        expectDelete("test🇧🇩", "test")
        expectDelete("বাংলা!", "বাংলা")

        println("GraphemeDeleteTest: $checks checks passed")
    }
}
