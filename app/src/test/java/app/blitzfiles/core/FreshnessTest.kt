package app.blitzfiles.core

import app.blitzfiles.browse.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreshnessTest {
    private fun listing(vararg paths: String) = Listing(null,
        PackedList(packList(paths.map(String::toByteArray), ByteArray(paths.size))))

    @Test
    fun theIndexIsNotWalkedAgainRightAfterAWalk() {
        assertEquals(0L, refreshWait(null, 5))
        assertEquals(30_000L, refreshWait(1_000, 1_000))
        assertEquals(10_000L, refreshWait(1_000, 21_000))
        assertEquals(0L, refreshWait(1_000, 90_000))
    }

    @Test
    fun onlyADifferenceReplacesWhatIsShown() {
        val shown = listing("/a", "/b")
        assertTrue(shown.sameEntries(listing("/a", "/b")))
        assertFalse(shown.sameEntries(listing("/b", "/a")))
        assertFalse(shown.sameEntries(listing("/a", "/b", "/c")))
        // What rows have read doesn't count: it is read again where it is seen.
        assertTrue(listing("/a", "/b").apply { setStats(0, longArrayOf(1, 2), 1) }.sameEntries(shown))
        assertFalse(shown.sameEntries(listing("/a", "/b").apply { dates = longArrayOf(1, 2) }))
    }

    @Test
    fun rowsOutOfSightAreReadAgainAndThoseInSightCompared() {
        val shown = listing("/a", "/b", "/c")
        shown.setStats(0, longArrayOf(1, 1, 2, 2, 3, 3), 3)
        shown.forgetOutside(1, 1)
        assertEquals(listOf(Listing.NOT_LOADED, 2L, Listing.NOT_LOADED), (0..2).map(shown::size))
    }

    @Test
    fun aMoreRecentAnswerKeepsWhatWasReadByPath() {
        val old = listing("/a", "/b")
        old.setStats(0, longArrayOf(1, 10, 2, 20), 2)
        val next = listing("/new", "/b", "/a")
        next.carryByPath(old)
        assertEquals(listOf(Listing.NOT_LOADED, 2L, 1L), (0..2).map(next::size))
        assertEquals(20L, next.modified(1))
    }

    @Test
    fun morePagesOnlyAddUnderWhatThereIs() {
        val shown = listing("/a", "/b")
        assertTrue(listing("/a", "/b", "/c").startsWith(shown))
        assertFalse(listing("/a", "/c", "/b").startsWith(shown))
        assertFalse(listing("/a").startsWith(shown))
    }

    @Test
    fun backReturnsOnlyFromTheFolderThatWasGoneTo() {
        val trip = Trip("/s/Download".toByteArray(), ByteArray(0), null)
        assertTrue(trip.isAt("/s/Download".toByteArray()))
        assertFalse(trip.isAt("/s/Download/inner".toByteArray()))
        assertFalse(trip.isAt(ByteArray(0)))
    }
}
