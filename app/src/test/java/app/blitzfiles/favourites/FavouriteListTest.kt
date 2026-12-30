package app.blitzfiles.favourites

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class FavouriteListTest {
    private val list = FavouriteList().apply {
        add("/s/Work".toByteArray(), true)
        add("/s/Work/tax.pdf".toByteArray(), false)
        add("/s/Workshop".toByteArray(), true)
    }

    private fun paths() = list.all.map { String(it.path) }

    @Test
    fun aRenameTakesTheFolderAndWhatIsInItAndNothingElse() {
        list.moved("/s/Work".toByteArray(), "/s/Old/Job".toByteArray())
        assertEquals(listOf("/s/Old/Job", "/s/Old/Job/tax.pdf", "/s/Workshop"), paths())
    }

    @Test
    fun aMissingOneIsKeptUntilRemoved() {
        list.present("/s/Work".toByteArray(), false)
        assertEquals(listOf(false, false, true), list.all.map { it.present })
        assertEquals(3, list.all.size)
        list.remove("/s/Work/tax.pdf".toByteArray())
        assertEquals(listOf("/s/Work", "/s/Workshop"), paths())
    }

    @Test
    fun addingTwiceKeepsOne() {
        list.add("/s/Work".toByteArray(), true)
        assertEquals(3, list.all.size)
    }

    @Test
    fun itIsReadAsWritten() {
        list.present("/s/Workshop".toByteArray(), false)
        val bytes = ByteArrayOutputStream()
        list.write(DataOutputStream(bytes))
        val read = FavouriteList()
        read.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        assertEquals(paths(), read.all.map { String(it.path) })
        assertEquals(list.all.map { it.folder to it.present }, read.all.map { it.folder to it.present })
    }
}
