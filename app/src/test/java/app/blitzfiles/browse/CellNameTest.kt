package app.blitzfiles.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CellNameTest {
    private fun of(name: String) = CellName.of(name, { it.length <= 10 }, { true })

    @Test
    fun aShortNameIsOneLine() = assertEquals("a.pdf", of("a.pdf").text)

    @Test
    fun aNameThatFitsTwoLinesIsWhole() {
        assertEquals("abcdefg_\nhijkl.pdf", of("abcdefg_hijkl.pdf").text)
        assertEquals("abcdefgh\nijklmn", of("abcdefgh ijklmn").text)
    }

    @Test
    fun aWordIsNeverBrokenAcrossLines() {
        assertEquals("abcd\u2026l.pdf", of("abcdefghijkl.pdf").text)
        assertEquals("abcd\u2026ijklm", of("abcdefghijklm").text)
        assertEquals("abcd\u2026ijklm\nnotes", of("abcdefghijklm notes").text)
    }

    @Test
    fun aNearlyEmptyFirstLineIsFilledWhereTheNameIsMadeOfParts() {
        fun filled(name: String) =
            CellName.of(name, { it.length <= 10 }, { true }, { it.length >= 6 }).text
        assertEquals("IMG_202612", filled("IMG_20261224_1812.jpg").substringBefore('\n'))
        assertEquals("abcdefg_\nhijkl.pdf", filled("abcdefg_hijkl.pdf"))
        assertEquals("abcd\u2026l.pdf", filled("abcdefghijkl.pdf"))
    }

    @Test
    fun lettersOfAShortenedWordAreFound() {
        for (name in listOf("abcdefghijklm", "abcdefghijklm notes")) {
            val shown = of(name)
            for (at in listOf(0, 3, 8, name.length - 1)) {
                assertEquals(name[at], shown.text[shown.shown(at)])
            }
            assertEquals('\u2026', shown.text[shown.shown(6)])
        }
    }

    @Test
    fun aLongNameKeepsItsEndAndExtension() {
        val name = "a_very_long_name_of_a_report_final_6.pdf"
        val shown = of(name)
        assertEquals("a_very_\n\u2026nal_6.pdf", shown.text)
        assertTrue(name.endsWith(shown.text.substringAfter('\u2026')))
    }

    @Test
    fun lettersAreFoundWhereTheyAreShown() {
        val name = "a_very_long_name_of_a_report_final_6.pdf"
        val shown = of(name)
        for (at in listOf(0, 6, name.length - 9, name.length - 1)) {
            assertEquals(name[at], shown.text[shown.shown(at)])
        }
        assertEquals('\u2026', shown.text[shown.shown(20)])
    }
}
