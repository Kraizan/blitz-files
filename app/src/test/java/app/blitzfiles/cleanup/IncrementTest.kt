package app.blitzfiles.cleanup

import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncrementTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val made = MadeUp(500, layouts = 8).shots.let { shots ->
        // Byte-for-byte copies under other names.
        shots + shots.filterIndexed { i, _ -> i % 25 == 0 }.map {
            val path = String(it.item.path).replace(".jpg", "-copy.jpg").toByteArray()
            MadeUp.Shot(Item(path, it.item.size, it.item.time + 5), it.print)
        }
    }

    private fun scans(shots: List<MadeUp.Shot> = made) = Scans(temporary.newFolder(), shots)

    private fun fromNothing(items: List<Item>, shots: List<MadeUp.Shot> = made) =
        scans(shots).also { assertTrue(it.run(items)) }.sets

    @Test
    fun photosArrivingAndLeavingInAnyOrderGiveWhatAFreshLookGives() {
        val random = Random(3)
        val order = made.shuffled(random).map { it.item }
        val scans = scans()
        val there = ArrayList<Item>()
        var next = 0
        var round = 0
        while (next < order.size) {
            val more = minOf(order.size - next, random.nextInt(1, 90))
            there.addAll(order.subList(next, next + more))
            next += more
            if (round++ % 2 == 1) repeat(random.nextInt(1, 20)) {
                if (there.size > 1) there.removeAt(random.nextInt(there.size))
            }
            assertTrue(scans.run(there))
            assertEquals("round $round", fromNothing(there), scans.sets)
        }
        assertTrue(scans.sets.size > 100)
    }

    @Test
    fun whenNothingChangedNothingIsDecodedOrCompared() {
        val items = made.map { it.item }
        val scans = scans()
        scans.run(items)
        val decodes = scans.decodes.get()
        val told = scans.told
        scans.run(items.reversed())
        // Nor with the prints cleared away, as Android may.
        scans.cache.delete()
        scans.run(items)
        assertEquals(decodes, scans.decodes.get())
        assertEquals(0, scans.compared)
        assertEquals(told, scans.told)
    }

    @Test
    fun onlyNewPhotosAreDecodedAndOldPairsAreNotComparedAgain() {
        val items = made.map { it.item }
        val scans = scans()
        scans.run(items.dropLast(10))
        val first = scans.compared
        val decodes = scans.decodes.get()
        scans.run(items)
        assertEquals(10, scans.decodes.get() - decodes)
        assertTrue("${scans.compared} of $first", scans.compared < first / 4)
        assertEquals(fromNothing(items), scans.sets)
    }

    @Test
    fun whatCouldNotBeToldIsAskedAgain() {
        val items = made.map { it.item }
        val scans = scans()
        scans.unreadable = true
        assertTrue(scans.run(items))
        scans.unreadable = false
        // One photo gone, so that there is something to do.
        assertTrue(scans.run(items.drop(1)))
        assertTrue(scans.compared > 0)
        assertEquals(fromNothing(items.drop(1)), scans.sets)
    }

    @Test
    fun aChangedFileIsLookedAtAfresh() {
        val changed = made.map { it }.toMutableList()
        val scans = scans()
        scans.run(changed.map { it.item })
        // Written over with another picture, under the same name.
        val old = changed[3]
        val other = MadeUp(1, seed = 99).shots.single().print
        changed[3] = MadeUp.Shot(Item(old.item.path, old.item.size, old.item.time + 100), other)
        val next = Scans(scans.memo.parentFile!!, changed)
        next.run(changed.map { it.item })
        assertEquals(fromNothing(changed.map { it.item }, changed), next.sets)
    }

    @Test
    fun aStoppedLookGoesOnWhereItStopped() {
        val items = made.map { it.item }
        val scans = scans()
        assertTrue(!scans.run(items, stopped = { scans.decodes.get() >= 200 }))
        assertTrue(scans.run(items))
        assertTrue("${scans.decodes.get()}", scans.decodes.get() <= items.size + 2)
        assertEquals(fromNothing(items), scans.sets)
    }

    @Test
    fun aDamagedFileIsKeptAsFarAsItIsSound() {
        val items = made.map { it.item }
        val scans = scans()
        scans.run(items)
        val whole = scans.sets
        val length = scans.memo.length()
        for (cut in listOf(length - 3, length / 2, 5L, 0L)) {
            RandomAccessFile(scans.memo, "rw").use { it.setLength(cut) }
            assertTrue(scans.run(items))
            assertEquals("cut at $cut", whole, scans.sets)
        }
        scans.memo.writeBytes(ByteArray(100) { 9 })
        assertTrue(scans.run(items))
        assertEquals(whole, scans.sets)
    }
}
