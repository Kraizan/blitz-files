package app.blitzfiles.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PagingTest {
    @Test
    fun theNextPageIsAskedForBeforeTheEndIsReached() {
        assertFalse(nearEnd(10, 200))
        assertTrue(nearEnd(140, 200))
        assertEquals(1000, nextLimit(200))
        assertEquals(SEARCH_LIMIT, nextLimit(0))
        assertEquals(Int.MAX_VALUE, nextLimit(Int.MAX_VALUE))
    }

    @Test
    fun theTitleSaysTheTrueTotalWhenItIsKnown() {
        assertEquals(12 to false, matchCount(12, -1, false))
        assertEquals(5432 to false, matchCount(200, 5432, true))
        // Not counted, or can't be: only the first ones.
        assertEquals(200 to true, matchCount(200, -1, true))
    }

    @Test
    fun eachSectionIsOrderedByItselfWithTiesAsTheyWere() {
        val keys = longArrayOf(1, 3, 3, 2, 9)
        assertEquals(listOf(1, 2, 0), highestFirst(keys, 0, 3))
        assertEquals(listOf(4, 3), highestFirst(keys, 3, 5))
        assertEquals(emptyList<Int>(), highestFirst(keys, 0, 0))
    }
}
