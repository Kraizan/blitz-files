package app.blitzfiles.similar

import org.junit.Assert.assertEquals
import org.junit.Test

class CollectionNameTest {
    @Test
    fun aTitleAllShareIsTheName() {
        assertEquals("Boarding Pass", collectionName(
            listOf("a.pdf", "b.pdf"), listOf("Boarding Pass", "BOARDING PASS")))
        assertEquals("Fees 2026 27", collectionName(listOf("a.pdf"), listOf("Fees 2026/27")))
    }

    @Test
    fun elseTheWordsAllNamesHave() {
        assertEquals("Rent Receipt", collectionName(
            listOf("Rent Receipt March.pdf", "rent_receipt_april 2026.pdf", "Receipt-Rent-5.pdf"),
            listOf("", "", "")))
        // One without the title: the names decide.
        assertEquals("Invoice", collectionName(
            listOf("Invoice 1.pdf", "Invoice 2.pdf"), listOf("Tax Invoice", "")))
    }

    @Test
    fun elseNothing() {
        assertEquals("", collectionName(listOf("lease.pdf", "ticket.pdf"), listOf("", "")))
        assertEquals("", collectionName(listOf("DOC-20260101-WA0003.pdf"), listOf("")))
        assertEquals("", collectionName(emptyList(), emptyList()))
    }
}
