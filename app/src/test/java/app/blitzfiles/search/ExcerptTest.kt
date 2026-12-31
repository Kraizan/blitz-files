package app.blitzfiles.search

import app.blitzfiles.core.Line
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExcerptTest {
    private fun word(line: Line) = line.text.substring(line.from, line.to)

    @Test
    fun takesTheLineWithTheWord() {
        val line = excerpt("Invoice\r\nElectricity charges for May\r\nTotal", "electricity", 1)!!
        assertEquals("Electricity charges for May", line.text)
        assertEquals("Electricity", word(line))
    }

    @Test
    fun cutsALongLineAtAWord() {
        val text = "one two three four five six seven FACTURACIÓN " + "más ".repeat(40)
        val line = excerpt(text, "facturacion", 0)!!
        assertEquals("FACTURACIÓN", word(line))
        assertEquals('\u2026', line.text.first())
        assert(line.text.length < 90)
    }

    @Test
    fun onlyAtTheStartOfAWord() {
        assertEquals("bill", word(excerpt("waybill and bill", "bill", 0)!!))
        assertNull(excerpt("waybill", "bill", 0))
        assertEquals("बिजली", word(excerpt("आपका बिजली बिल", "बिजली", 0)!!))
        assertNull(excerpt("", "bill", 0))
    }
}
