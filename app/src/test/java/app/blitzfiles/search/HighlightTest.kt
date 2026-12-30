package app.blitzfiles.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class HighlightTest {
    private fun check(name: String, query: String, vararg expected: Int) =
        assertArrayEquals(expected, Highlight.ranges(name, Highlight.words(query)))

    @Test fun ignoresCase() = check("Holiday_Photo.JPG", "photo jpg", 8, 13, 14, 17)

    // U+0130 lowercases to two code points; positions after it must not shift.
    @Test fun lengthChangingLowercase() {
        check("\u0130stanbul.txt", "bul", 5, 8)
        check("\u0130stanbul.txt", "i", 0, 1)
        check("a\u0130b", "\u0130b", 1, 3)
    }

    @Test fun surrogatePairs() = check("\uD83D\uDE00 Report", "report", 3, 9)

    @Test fun prefersStartOfWord() = check("xpay pay.pdf", "pay", 5, 8)

    @Test fun mergesOverlaps() = check("abcd", "abc bcd", 0, 4)

    @Test fun folderWordsAreNotMarked() = check("scan.pdf", "docs/scan", 0, 4)

    @Test fun noMatch() = check("abc", "z")

    @Test
    fun aSimilarMatchMarksItsWholeWord() {
        fun marked(name: String, vararg ranges: Int) =
            Highlight.wholeWords(name, ranges).toList()
        assertEquals(listOf(0, 7), marked("Aadhaar.pdf", 1, 7))
        assertEquals(listOf(3, 10), marked("my_Aadhaar card", 5, 8))
        assertEquals(listOf(0, 7), marked("Aadhaar", 0, 2, 4, 7))
    }
}
