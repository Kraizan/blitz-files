package app.blitzfiles.search

import org.junit.Assert.assertEquals
import org.junit.Test

class FiltersTest {
    private fun on(vararg bits: Int) = bits.fold(0) { all, bit -> Filters.toggle(all, bit) }

    @Test
    fun severalTypesAndFoldersStayOn() {
        // Images, PDF, Sheets, Documents, WhatsApp, Downloads, this week.
        val all = intArrayOf(0, 14, 15, 3, 6, 8, 11)
        val bits = on(*all)
        assertEquals(all.fold(0) { a, b -> a or (1 shl b) }, bits)
        for (bit in all) {
            assertEquals(bits and (1 shl bit).inv(), Filters.toggle(bits, bit))
        }
    }

    @Test
    fun oneTimeAtATime() {
        assertEquals((1 shl 14) or (1 shl 11), on(14, 10, 11))
        assertEquals(1 shl 14, on(14, 11, 11))
    }

    @Test
    fun pdfAndSheetsAreTypesOfTheEngine() {
        assertEquals(1 or 64, Filters.types(on(0, 14)))
        assertEquals(8 or 64 or 128, Filters.types(on(3, 14, 15, 6, 11)))
        assertEquals(0, Filters.types(on(6, 11)))
    }
}
