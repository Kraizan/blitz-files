package app.blitzfiles.search

import app.blitzfiles.core.Line
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class InsideResultsTest {
    private fun list(vararg names: String) =
        PackedList(packList(names.map { it.toByteArray() }, ByteArray(names.size)))

    private fun paths(listing: Listing) =
        (0 until listing.list.count).map { String(listing.list.entry(it)) }

    private fun answer(names: List<String>, pages: List<Int>, terms: List<String>): ByteArray {
        val packed = list(*names.toTypedArray()).bytes
        val length = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(packed.size)
        return length.array() + packed + ByteArray(pages.size) { pages[it].toByte() } +
            terms.joinToString("") { "$it\n" }.toByteArray()
    }

    @Test
    fun readsTheAnswer() {
        val hits = InsideHits.parse(answer(listOf("/a.pdf", "/b.pdf"), listOf(0, 41),
            listOf("bill", "बिजली")))
        assertEquals(2, hits.size)
        assertEquals(41, hits.pages[1])
        assertEquals("बिजली", hits.terms[1])
        assertEquals(0, InsideHits.parse(ByteArray(0)).size)
        assertEquals(0, InsideHits.parse(ByteArray(4)).size)
    }

    @Test
    fun followsTheNamesAndRepeatsNone() {
        val named = Listing(null, list("/s/bill.pdf", "/s/old bill.pdf"), listOf("bill"))
        val hits = InsideHits.parse(answer(listOf("/s/bill.pdf", "/s/x.pdf"), listOf(1, 2),
            listOf("bill", "bill")))
        val made = withInside(named, hits)
        assertEquals(listOf("/s/bill.pdf", "/s/old bill.pdf", "/s/x.pdf"), paths(made))
        assertEquals(2, made.inside!!.from)
        assertEquals(2, made.inside!!.pages[0])
        assertNull(withInside(named, InsideHits.NONE).inside)

        // Rows found inside stay, with their lines, while the next words are looked up.
        made.inside!!.lines.set(0, Line(2, "a bill", 2, 6))
        val next = carriedInside(Listing(null, list("/s/bill.pdf"), listOf("bills")), made)
        assertEquals(listOf("/s/bill.pdf", "/s/x.pdf"), paths(next))
        assertEquals("a bill", next.inside!!.lines.get(0).text)

        // Files that have gone take their page and word with them.
        val left = made.without(setOf(keyOf("/s/bill.pdf".toByteArray())))!!
        assertEquals(1, left.inside!!.from)
        assertEquals("a bill", left.inside!!.lines.get(0).text)
        assertNull(made.without(setOf(keyOf("/s/x.pdf".toByteArray())))!!.inside)
    }
}
