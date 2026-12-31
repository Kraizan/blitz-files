package app.blitzfiles.similar

import app.blitzfiles.core.PackedList
import app.blitzfiles.core.packList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlikeListTest {
    private val asked = "/made/up/a.pdf".toByteArray()
    private val copy = "/made/up/a (1).pdf".toByteArray()
    private val other = "/made/up/b.pdf".toByteArray()

    private fun answer(list: ByteArray) = ByteBuffer.allocate(4 + list.size + 8)
        .order(ByteOrder.LITTLE_ENDIAN).putInt(list.size).put(list).putFloat(1f).putFloat(0.5f)
        .array()

    @Test
    fun theFileIsOnTopAndCopiesAreKnown() {
        val made = AlikeList.parse(asked, answer(packList(listOf(copy, other), byteArrayOf(1, 0))))
        assertEquals(3, made.list.count)
        assertArrayEquals(asked, made.path(0))
        assertArrayEquals(copy, made.path(1))
        assertTrue(made.alike!!.isCopy(copy))
        assertFalse(made.alike!!.isCopy(other))
        // No entry reads as a folder.
        assertTrue((0 until 3).none { made.list.type(it) == PackedList.DIRECTORY })
        assertArrayEquals(made.place, AlikeList.place(asked))
        // What is left after a delete is still such a list.
        val left = made.without(setOf(app.blitzfiles.core.keyOf(other)))!!
        assertArrayEquals(made.place, left.place)
    }

    @Test
    fun noMatchesIsAnEmptyList() {
        val made = AlikeList.parse(asked, ByteArray(4))
        assertEquals(0, made.list.count)
        assertArrayEquals(AlikeList.place(asked), made.place)
    }

    @Test
    fun onlyItsOwnPlacesAreTaken() {
        assertArrayEquals(asked, AlikeList.pathOf(AlikeList.place(asked)))
        assertNull(AlikeList.pathOf(asked))
        assertNull(AlikeList.pathOf(ByteArray(0)))
        assertNull(AlikeList.pathOf(byteArrayOf(0, 1)))
    }

    @Test
    fun pdfsAreToldByName() {
        assertTrue(isPdfName("/a/b.PDF".toByteArray()))
        assertFalse(isPdfName("/a/.pdf".toByteArray()))
        assertFalse(isPdfName("/a/b.pdfx".toByteArray()))
        assertFalse(isPdfName("pdf".toByteArray()))
    }
}
