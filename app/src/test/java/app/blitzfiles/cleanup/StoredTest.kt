package app.blitzfiles.cleanup

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoredTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun item(path: String, size: Long = 1, set: Int = 0) =
        Item(path.toByteArray(), size, 7, set)

    private val stored = Stored(mapOf(
        Section.DUPLICATES to listOf(item("/s/a", 9), item("/s/b", 9)),
        Section.OLD_FILES to listOf(item("/s/é.txt")),
    ), 42, true)

    private fun names(read: Stored, section: Section) =
        read.sections[section]?.map { "${String(it.path)} ${it.size} ${it.time} ${it.set}" }

    @Test
    fun whatIsKeptIsReadBackAsItWas() {
        val file = File(temporary.root, "cleanup/findings")
        assertTrue(stored.write(file))
        val read = Stored.read(file)
        assertEquals(42, read.duplicatesKey)
        assertTrue(read.photosDone)
        for (section in Section.entries) assertEquals(names(stored, section), names(read, section))
        assertFalse(File(file.path + ".new").exists())
    }

    @Test
    fun aDamagedOrForeignFileGivesWhatIsSoundOfIt() {
        val file = temporary.newFile()
        stored.write(file)
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 1) }
        val read = Stored.read(file)
        // The list that was cut short is gone whole; the one before stands.
        assertEquals(1, read.sections.size)
        file.writeBytes(ByteArray(64) { 3 })
        assertTrue(Stored.read(file).sections.isEmpty())
        assertTrue(Stored.read(File(temporary.root, "none")).sections.isEmpty())
    }

    @Test
    fun anOpenedFileCountsForAYearAndTheLogStaysSmall() {
        val file = File(temporary.root, "cleanup/opened")
        val log = OpenedLog(file)
        val now = 2_000_000_000L
        log.note("/s/old".toByteArray(), now - YEAR_SECONDS - 1)
        log.note("/s/new".toByteArray(), now - 10)
        assertFalse(log.openedSince(now)("/s/old".toByteArray()))
        assertTrue(log.openedSince(now)("/s/new".toByteArray()))
        assertFalse(log.openedSince(now)("/s/never".toByteArray()))
        // Cut short, as by a full disk.
        file.appendBytes(byteArrayOf(1, 2, 3))
        log.note("/s/after".toByteArray(), now)
        assertTrue(log.openedSince(now)("/s/after".toByteArray()))
        repeat(MOST_OPENED * 2) { log.note("/s/$it".toByteArray(), now) }
        assertTrue(file.length() <= MOST_OPENED * 16L)
        assertTrue(log.openedSince(now)("/s/${MOST_OPENED * 2 - 1}".toByteArray()))
    }
}
