package app.blitzfiles.similar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestedNameTest {
    @Test
    fun keepsTheExtensionAndDropsWhatNamesCannotHave() {
        assertEquals("Boarding Pass.PDF", suggestedName("Boarding Pass", "Print(1).PDF"))
        assertEquals("Invoice 2026 27 draft.pdf",
            suggestedName(" Invoice 2026/27: \"draft\"? ", "1.pdf"))
        assertEquals("hidden.pdf", suggestedName("..hidden..", "1.pdf"))
    }

    @Test
    fun nothingToOffer() {
        assertNull(suggestedName("//??", "1.pdf"))
        assertNull(suggestedName("Lease", "Lease.pdf"))
    }

    @Test
    fun aLongTitleIsCutBetweenLetters() {
        val name = suggestedName("\uD83D\uDE00".repeat(100), "1.pdf")!!
        assertTrue(name.toByteArray().size <= 255)
        assertEquals("\uD83D\uDE00".repeat(62) + ".pdf", name)
    }
}
