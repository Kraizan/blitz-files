package app.blitzfiles.collections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class CollectionListTest {
    private val list = CollectionList()

    private fun path(name: String) = "/s/$name".toByteArray()

    private fun member(name: String, size: Long = 1, time: Long = 1, folder: Boolean = false) =
        Member(path(name), folder, size, time, 100)

    private fun create(id: String, name: String = id) = list.create(id, name, 1)!!

    private fun names(id: String) = list.get(id)!!.members.map { String(it.path).removePrefix("/s/") }

    private fun bytes(of: CollectionList = list) = ByteArrayOutputStream().also {
        of.write(DataOutputStream(it))
    }.toByteArray()

    private fun read(bytes: ByteArray): Pair<CollectionList, Boolean> {
        val read = CollectionList()
        val whole = read.read(DataInputStream(ByteArrayInputStream(bytes)))
        return read to whole
    }

    @Test
    fun addingKeepsTheOrderAndSaysWhatWasNew() {
        create("trip")
        list.add("trip", listOf(member("a"), member("b")), 2)
        val added = list.add("trip", listOf(member("b"), member("c"), member("c")), 3)
        assertEquals(listOf("/s/c"), added.map { String(it) })
        assertEquals(listOf("a", "b", "c"), names("trip"))
        assertEquals(3, list.get("trip")!!.used)
    }

    @Test
    fun aRemovalIsUndoneWhereItWas() {
        create("trip")
        list.add("trip", listOf(member("a"), member("b"), member("c"), member("d")), 2)
        val removed = list.remove("trip", listOf(path("b"), path("d")))
        assertEquals(listOf("a", "c"), names("trip"))
        list.putBack("trip", removed)
        assertEquals(listOf("a", "b", "c", "d"), names("trip"))
        // Undone twice, nothing doubles.
        list.putBack("trip", removed)
        assertEquals(4, names("trip").size)
    }

    @Test
    fun aSavedSearchTakesNoFiles() {
        list.create("s", "Bills", 1, SavedSearch("bill", ""))
        assertTrue(list.add("s", listOf(member("a")), 2).isEmpty())
        assertTrue(list.byUse().isEmpty())
    }

    @Test
    fun newOnesComeFirstAndTheSheetGoesByUse() {
        create("a")
        create("b")
        create("c")
        assertEquals(listOf("c", "b", "a"), list.all.map { it.id })
        list.add("a", listOf(member("x")), 9)
        list.add("b", listOf(member("x")), 5)
        assertEquals(listOf("a", "b", "c"), list.byUse().map { it.id })
    }

    @Test
    fun renamedMovedDeletedAndRestored() {
        create("a")
        create("b")
        create("c")
        list.rename("b", "Better")
        list.shift("a", -1)
        assertEquals(listOf("c", "a", "b"), list.all.map { it.id })
        // Past an end it stays.
        list.shift("c", -1)
        list.shift("b", 1)
        assertEquals(listOf("c", "a", "b"), list.all.map { it.id })
        val deleted = list.delete("a")!!
        assertEquals(listOf("c", "b"), list.all.map { it.id })
        list.restore(deleted)
        assertEquals(listOf("c", "a", "b"), list.all.map { it.id })
        assertEquals("Better", list.get("b")!!.name)
    }

    @Test
    fun homeTakesEightInTheUsersOrder() {
        for (i in 1..10) create("$i")
        assertEquals((8 downTo 1).map { "$it" }, list.home().map { it.id })
        assertFalse(list.pin("9", true))
        assertTrue(list.pin("8", false))
        assertTrue(list.pin("9", true))
        assertEquals("9", list.home().first().id)
        // Its place was taken while it was gone.
        val deleted = list.delete("9")!!
        list.pin("8", true)
        list.restore(deleted)
        assertFalse(list.get("9")!!.pinned)
        assertEquals(8, list.home().size)
    }

    @Test
    fun membersFollowTheAppsMovesAndRenames() {
        create("a")
        create("b")
        list.add("a", listOf(member("Work", folder = true), member("Work/tax.pdf"),
            member("Workshop")), 2)
        list.add("b", listOf(member("Work/tax.pdf")), 2)
        assertTrue(list.moved(path("Work"), path("Old/Job")))
        assertEquals(listOf("Old/Job", "Old/Job/tax.pdf", "Workshop"), names("a"))
        assertEquals(listOf("Old/Job/tax.pdf"), names("b"))
        assertFalse(list.moved(path("Nothing"), path("x")))
        // Moved over another member, the two are one.
        assertTrue(list.moved(path("Workshop"), path("Old/Job/tax.pdf")))
        assertEquals(listOf("Old/Job", "Old/Job/tax.pdf"), names("a"))
    }

    @Test
    fun theBinHidesAndGivesBack() {
        create("a")
        list.add("a", listOf(member("Work", folder = true), member("Work/x"), member("y")), 2)
        assertTrue(list.binned(path("Work"), true))
        val members = list.get("a")!!.members
        assertEquals(listOf(false, false, true), members.map { it.present })
        assertEquals(listOf(true, true, false), members.map { it.binned })
        assertTrue(list.binned(path("Work"), false))
        assertEquals(listOf(true, true, true), members.map { it.present })
        assertEquals(listOf(false, false, false), members.map { it.binned })
    }

    @Test
    fun aMissingFileIsKept() {
        create("a")
        list.add("a", listOf(member("x")), 2)
        val members = list.get("a")!!.members
        members[0] = members[0].there(false)
        val (read, whole) = read(bytes())
        assertTrue(whole)
        assertFalse(read.get("a")!!.members.single().present)
        // Another added at its path takes its place.
        list.add("a", listOf(member("x", size = 7)), 3)
        assertEquals(7, members.single().size)
        assertTrue(members.single().present)
    }

    @Test
    fun itIsReadAsWritten() {
        create("a", "Trip \u00e9")
        list.add("a", listOf(member("x", 5, 6), member("d", folder = true)), 2)
        list.create("s", "Bills", 3, SavedSearch("bill", "f\u0000g"))
        list.pin("a", false)
        val (read, whole) = read(bytes())
        assertTrue(whole)
        assertEquals(bytes().toList(), bytes(read).toList())
        assertEquals("f\u0000g", read.get("s")!!.search!!.filters)
        assertEquals("Trip \u00e9", read.get("a")!!.name)
    }

    @Test
    fun aDamagedFileKeepsWhatWasWhole() {
        create("second")
        list.add("second", listOf(member("x"), member("y")), 2)
        create("first")
        val all = bytes()
        val (cut, whole) = read(all.copyOf(all.size - 5))
        assertFalse(whole)
        assertEquals(listOf("first"), cut.all.map { it.id })
        for (bad in listOf(ByteArray(0), "nonsense".toByteArray(), ByteArray(64) { -1 })) {
            val (none, ok) = read(bad)
            assertFalse(ok)
            assertNull(none.all.firstOrNull())
        }
    }

    @Test
    fun savedSearchesOfTheOldFileAreKept() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            writeInt(1)
            // One group's record, which is dropped.
            writeInt(1)
            writeUTF("w:bank")
            writeUTF("bank")
            writeUTF("My bank")
            writeBoolean(true)
            writeUTF("")
            writeInt(1)
            writeUTF("2:20")
            writeInt(2)
            writeUTF("1:10")
            writeUTF("2:20")
            writeLong(5)
            writeInt(2)
            writeUTF("id1")
            writeUTF("Bills")
            writeUTF("bill")
            writeUTF((0..10).joinToString("\u0000") { if (it == 10) "w:bank" else "p$it" })
            writeUTF("id2")
            writeUTF("Short")
            writeUTF("")
            writeUTF("a\u0000b")
        }
        val old = oldSearches(ByteArrayInputStream(bytes.toByteArray()))
        assertEquals(listOf("Bills", "Short"), old.map { it.name })
        assertEquals("bill", old[0].search!!.query)
        assertEquals((0..9).map { "p$it" } + "", old[0].search!!.filters.split('\u0000'))
        assertEquals("a\u0000b", old[1].search!!.filters)
        assertTrue(old.all { it.pinned })
        assertTrue(oldSearches(ByteArrayInputStream("junk".toByteArray())).isEmpty())
    }
}
