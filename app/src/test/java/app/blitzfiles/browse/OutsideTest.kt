package app.blitzfiles.browse

import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.packList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutsideTest {
    private fun list(vararg names: String) = PackedList(packList(names.map { it.toByteArray() }))

    @Test
    fun onlyChangedAndNewEntriesAreReadAgain() {
        // By size, so not in name order.
        val shown = Listing("/s".toByteArray(), list("c", "a", "b"))
        shown.setStats(0, longArrayOf(30, 3, 10, 1, 20, 2), 3)
        val into = LongArray(8) { -1 }
        val unread = Sorting.unread(list("a", "b", "c", "d"), shown, setOf("b", "gone"), into)
        assertEquals(listOf(1, 3), unread)
        assertArrayEquals(longArrayOf(10, 1, -1, -1, 30, 3, -1, -1), into)
    }

    @Test
    fun namesAreTakenOnceAndGivenUpWhenEventsMayBeLost() {
        val touched = Touched()
        touched.add("a")
        touched.add("b")
        touched.add("a")
        assertEquals(setOf("a", "b"), touched.take())
        assertEquals(emptySet<String>(), touched.take())
        touched.add("a")
        touched.add(null)
        assertNull(touched.take())
        repeat(1000) { touched.add("a") }
        assertNull(touched.take())
        assertEquals(emptySet<String>(), touched.take())
    }

    @Test
    fun aSingleChangeIsToldPromptlyAndAStreamLessOften() {
        var gather = gatherFor(1500, null)
        assertEquals(1500, gather)
        val stream = List(4) {
            gather = gatherFor(gather, 10)
            gather
        }
        assertEquals(listOf(3000L, 6000L, 12_000L, 12_000L), stream)
        assertEquals(1500, gatherFor(gather, 5000))
    }
}
