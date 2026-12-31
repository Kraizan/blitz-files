package app.blitzfiles.browse

import app.blitzfiles.core.Order
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.SORT_DATE
import app.blitzfiles.core.SORT_NAME
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.core.SORT_TYPE
import app.blitzfiles.core.packList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SortingTest {
    private val dir = "/s/a".toByteArray()
    private val names = listOf("x", "y", "f.txt").map(String::toByteArray)
    private val raw = PackedList(packList(names, byteArrayOf(1, 1, 0)))

    private fun keys(vararg paths: String) = paths.toSet()

    private fun put(of: String, names: List<String>, vararg bytes: Long) =
        FolderSizes.put(of.toByteArray(), names.map(String::toByteArray), bytes, false)

    @Before
    fun empty() = FolderSizes.clear()

    @Test
    fun anOrderKeepsFoldersFirstThroughEveryChoice() {
        for (by in listOf(SORT_NAME, SORT_DATE, SORT_SIZE, SORT_TYPE)) {
            for (descending in listOf(false, true)) {
                for (first in listOf(false, true)) {
                    val order = Order(by, descending, first)
                    assertEquals(order, Order.of(order.code))
                    assertEquals(first, order.choose(SORT_SIZE).foldersFirst)
                }
            }
        }
        // What was saved before there was the choice.
        assertEquals(Order(SORT_SIZE, true, true), Order.of(5))
        assertTrue(Order.NAME.isName)
        assertFalse(Order(SORT_NAME, false, false).isName)
    }

    @Test
    fun totalsAreUsedOnlyWhenEveryFolderHasOne() {
        assertNull(FolderSizes.of(dir, raw, false))
        put("/s/a", listOf("x"), 5)
        assertNull(FolderSizes.of(dir, raw, false))
        put("/s/a", listOf("y"), 7)
        assertArrayEquals(longArrayOf(5, 7, -1), FolderSizes.of(dir, raw, false))
        assertTrue(FolderSizes.fresh(dir, raw, false))
        // With hidden files counted, they are other numbers.
        assertNull(FolderSizes.of(dir, raw, true))
    }

    @Test
    fun aChangeDropsWhatItTouchedAndRechecksWhatHoldsIt() {
        put("/s", listOf("a", "b"), 12, 1)
        put("/s/a", listOf("x", "y"), 5, 7)
        put("/s/a/x", listOf("deep"), 2)
        FolderSizes.drop(keys("/s/a/x/new.txt"))
        val top = PackedList(packList(listOf("a", "b").map(String::toByteArray), byteArrayOf(1, 1)))
        // Still shown, but to be added up again.
        assertArrayEquals(longArrayOf(12, 1), FolderSizes.of("/s".toByteArray(), top, false))
        assertFalse(FolderSizes.fresh("/s".toByteArray(), top, false))
        assertFalse(FolderSizes.fresh(dir, raw, false))
        FolderSizes.drop(keys("/s/a"))
        assertNull(FolderSizes.of(dir, raw, false))
        assertNull(FolderSizes.of("/s".toByteArray(), top, false))
    }

    @Test
    fun anUnfinishedTotalIsNotKept() {
        assertFalse(put("/s/a", listOf("x", "y"), 5, -1))
        assertNull(FolderSizes.of(dir, raw, false))
        put("/s/a", listOf("y"), 0)
        assertArrayEquals(longArrayOf(5, 0, -1), FolderSizes.of(dir, raw, false))
        FolderSizes.outdated(dir)
        FolderSizes.outdatedAll()
        assertFalse(FolderSizes.fresh(dir, raw, false))
    }
}
