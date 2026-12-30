package app.blitzfiles.search

import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import org.junit.Assert.assertEquals
import org.junit.Test

class CombinedTest {
    private fun list(vararg paths: String) =
        PackedList(packList(paths.map { it.toByteArray() }))

    private fun paths(listing: Listing) =
        (0 until listing.list.count).map { String(listing.path(it)) }

    @Test fun exactStayFirstAndAreNotRepeated() {
        val made = combined(list("/a", "/b"), list("/origin", "/b", "/near"), 0, 1, emptyList())
        assertEquals(listOf("/a", "/b", "/origin", "/near"), paths(made))
        assertEquals(2, made.extraFrom)
        assertEquals(3, made.similarFrom)
    }

    @Test fun noHeadingWithoutSimilarNames() {
        val made = combined(list("/a"), list("/origin"), 0, 1, emptyList())
        assertEquals(-1, made.similarFrom)
    }

    @Test fun removingKeepsTheHeadingInPlace() {
        val made = combined(list("/a", "/b"), list("/origin", "/near", "/far"), 0, 1, emptyList())
        val without = made.without(setOf(keyOf("/a".toByteArray())))!!
        assertEquals(1, without.extraFrom)
        assertEquals(2, without.similarFrom)
        val gone = made.without(setOf("/near", "/far").map { keyOf(it.toByteArray()) }.toSet())!!
        assertEquals(-1, gone.similarFrom)
    }

    @Test fun thePreviousSimilarNamesCanBeCarried() {
        val before = combined(list("/a"), list("/origin", "/near"), 0, 1, emptyList())
        val next = combined(list("/b"), before.list, before.extraFrom,
            before.similarFrom - before.extraFrom, emptyList())
        assertEquals(listOf("/b", "/origin", "/near"), paths(next))
        assertEquals(2, next.similarFrom)
    }
}
