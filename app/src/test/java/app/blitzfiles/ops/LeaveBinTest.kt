package app.blitzfiles.ops

import app.blitzfiles.browse.hasPreview
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Going anywhere else leaves the recycle bin whole, so a folder never shows with it. */
class LeaveBinTest {
    @After
    fun reset() = Session.clear()

    @Test
    fun theBinAndItsSelectionGoTogether() {
        Session.binOpen = true
        Session.binSelected.add("a")
        assertTrue(Session.leaveBin())
        assertFalse(Session.binOpen)
        assertTrue(Session.binSelected.isEmpty())
        assertFalse(Session.leaveBin())
    }

    @Test
    fun choosingWhereToRestoreToComesBack() {
        Session.binOpen = true
        Session.pick = Pick(OpKind.RESTORE, emptyList(), emptyList(), emptyList())
        assertFalse(Session.leaveBin())
        assertTrue(Session.binOpen)
    }

    @Test
    fun previewsGoByTheOriginalName() {
        assertEquals(listOf(true, true, true, false, false),
            listOf("a.JPG", "b.mp4", "c d.pdf", "e.apk", "data").map(::hasPreview))
    }
}
