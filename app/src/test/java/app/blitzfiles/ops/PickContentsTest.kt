package app.blitzfiles.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickContentsTest {
    private fun bytes(vararg names: String) = names.map { it.toByteArray() }
    private fun text(list: List<ByteArray>) = list.map { String(it) }

    @Test
    fun leavingOutKeepsTheListsInStep() {
        val pick = Pick(OpKind.RESTORE, bytes("1", "2", "3"), bytes("a", "b", "c"),
            listOf(false, true, false), listOf("/x/a".toByteArray(), null, "/x/c".toByteArray()),
            bytes("/bin/a", "/bin/b", "/bin/c"))
        val left = pick.without(1)!!
        assertEquals(listOf("1", "3"), text(left.sources))
        assertEquals(listOf("a", "c"), text(left.names))
        assertEquals(listOf(false, false), left.folders)
        assertEquals(listOf("/x/a", "/x/c"), left.places.map { String(it!!) })
        assertEquals(listOf("/bin/a", "/bin/c"), text(left.held))
        assertEquals(2, left.count)
        assertEquals(3, pick.count)
    }

    @Test
    fun theLastOneLeavesNothing() {
        assertNull(Pick(OpKind.MOVE, bytes("/a"), bytes("a"), listOf(false)).without(0))
    }

    @Test
    fun whatWasChosenInAnArchiveIsLeftOutOfItNotTheArchive() {
        val pick = Pick(OpKind.EXTRACT, bytes("/z.zip"), bytes("z.zip"), listOf(false),
            inner = bytes("d/a", "d/b"), innerFolders = listOf(true, false))
        assertEquals(2, pick.count)
        val left = pick.without(0)!!
        assertEquals(listOf("d/b"), text(left.inner))
        assertEquals(listOf(false), left.innerFolders)
        assertEquals(1, left.sources.size)
        // Never the whole archive instead.
        assertNull(left.without(0))
    }

    @Test
    fun theTotalWaitsForEveryItemLeft() {
        val sizes = PickSizes(3)
        sizes.set(0, 5)
        sizes.set(2, 7)
        assertEquals(-1, sizes.total())
        sizes.removeAt(1)
        assertEquals(12, sizes.total())
        sizes.removeAt(0)
        assertEquals(2, sizes.item(0))
        assertEquals(7, sizes.total())
    }
}
