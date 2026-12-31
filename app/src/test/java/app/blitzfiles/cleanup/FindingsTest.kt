package app.blitzfiles.cleanup

import java.nio.ByteBuffer
import java.nio.ByteOrder
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FindingsTest {
    private fun item(path: String, size: Long, set: Int = 0) = Item(path.toByteArray(), size, 1, set)

    private fun names(items: List<Item>) = items.map { String(it.path) }

    private val findings = Findings().apply {
        put(Section.DUPLICATES, listOf(item("/s/new", 10, 0), item("/s/Download/old", 10, 0),
            item("/s/a", 4, 1), item("/s/b", 4, 1), item("/s/c", 4, 1)))
        put(Section.LARGE, listOf(item("/s/film", 100), item("/s/Download/old", 10)))
        put(Section.OLD_DOWNLOADS, listOf(item("/s/Download/old", 10)))
    }

    @Test
    fun duplicatesCountAllButTheNewestOfEachSet() {
        assertEquals(18, findings.bytes(Section.DUPLICATES))
        assertEquals(110, findings.bytes(Section.LARGE))
    }

    @Test
    fun theTotalCountsEachFileOnce() {
        // old (in three sections), film, b, c and the bin.
        assertEquals(10 + 100 + 4 + 4 + 7, findings.total(7))
        assertEquals(118, findings.total(-1))
    }

    @Test
    fun whatLeavesItsPlaceLeavesEveryListAndComesBack() {
        findings.drop(listOf(keyOf("/s/Download".toByteArray())))
        assertEquals(listOf("/s/a", "/s/b", "/s/c"), names(findings.items(Section.DUPLICATES)))
        assertEquals(listOf("/s/film"), names(findings.items(Section.LARGE)))
        assertTrue(findings.restore(listOf(keyOf("/s/Download".toByteArray()))))
        assertFalse(findings.restore(listOf(keyOf("/s/film".toByteArray()))))
        assertEquals(5, findings.count(Section.DUPLICATES))
        assertEquals(10, findings.sizeOf("/s/Download/old".toByteArray()))
    }

    @Test
    fun aSectionIsReadAsTheScanWritesIt() {
        val list = packList(listOf("/a".toByteArray(), "/bb".toByteArray()))
        val data = ByteBuffer.allocate(4 + list.size + 40).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(list.size).put(list)
        data.putLong(5).putLong(6).putInt(0).putLong(7).putLong(8).putInt(1)
        val read = Findings.read(data.array(), 1).single()
        assertEquals(listOf("/a", "/bb"), names(read))
        assertEquals(listOf(5L, 6L, 0L, 7L, 8L, 1L),
            read.flatMap { listOf(it.size, it.time, it.set.toLong()) })
    }

    private fun kept(chosen: List<String>, there: (Item) -> Boolean = findings::stays) =
        names(Findings.wholeSets(findings.all(Section.DUPLICATES),
            chosen.mapTo(HashSet()) { keyOf(it.toByteArray()) }, there))

    @Test
    fun aSetTakenWholeIsCountedAndItsNewestIsTheOneToKeep() {
        assertEquals(emptyList<String>(), kept(listOf("/s/new", "/s/a", "/s/b")))
        assertEquals(listOf("/s/new", "/s/a"),
            kept(listOf("/s/new", "/s/Download/old", "/s/a", "/s/b", "/s/c", "/s/film")))
    }

    @Test
    fun whatIsNoLongerThereLeavesNoCopyBehind() {
        findings.drop(listOf(keyOf("/s/new".toByteArray())))
        assertEquals(listOf("/s/Download/old"), kept(listOf("/s/Download/old")))
        // Deleted or changed by another app, as storage says.
        assertEquals(listOf("/s/a"), kept(listOf("/s/a", "/s/b")) { String(it.path) != "/s/c" })
    }
}
