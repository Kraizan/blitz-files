package app.blitzfiles.ops

import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.packList
import app.blitzfiles.home.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Holding a recent card: the file is found by its path, and leaving goes back home. */
class SelectFromHomeTest {
    private val paths = listOf("/s/a.jpg", "/s/dir/b.pdf")
    private val recent = Listing(null,
        PackedList(packList(paths.map { it.toByteArray() }, ByteArray(paths.size))),
        category = Category.RECENT)

    @Test
    fun theHeldFileIsFoundByItsPath() {
        assertEquals(1, recent.indexOf("/s/dir/b.pdf".toByteArray()))
        assertEquals(-1, recent.indexOf("/s/gone".toByteArray()))
    }

    @Test
    fun backWithNothingDoneGoesHome() {
        val selection = Selection()
        selection.set(recent, 1, true)
        selection.fromHome = true
        assertTrue(selection.dismiss())
        assertFalse(selection.active)
        assertFalse(selection.dismiss())
    }

    @Test
    fun aSelectionEndedByAnActionStaysInTheList() {
        val selection = Selection()
        selection.set(recent, 0, true)
        selection.fromHome = true
        // What running an action does.
        selection.clear()
        assertFalse(selection.fromHome)
    }
}
