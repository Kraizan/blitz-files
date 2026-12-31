package app.blitzfiles.similar

import org.junit.Assert.assertEquals
import org.junit.Test

/** Every letter is one wide. */
class TitleLineTest {
    private val parts = listOf(Part("1 MB", 0), Part("3 Jan", 1))

    private fun line(width: Int, title: String = "Boarding Pass", lead: String = "") = titleLine(
        title, parts, width.toFloat(), 8f, { it.length.toFloat() },
        { text, room -> text.take(maxOf(0, room.toInt() - 1)) + "\u2026" }, lead)

    @Test
    fun allWholeWhereThereIsRoom() {
        assertEquals("Boarding Pass \u00b7 1 MB \u00b7 3 Jan", line(40))
    }

    @Test
    fun theTitleIsCutWhileEnoughOfItShows() {
        assertEquals("Boarding\u2026 \u00b7 1 MB \u00b7 3 Jan", line(24))
    }

    @Test
    fun thenTheLessUsefulPartMakesWay() {
        assertEquals("Boarding Pass \u00b7 3 Jan", line(22))
        assertEquals("Boarding Pass", line(15))
        assertEquals("Board\u2026", line(6))
    }

    @Test
    fun theLeadStays() {
        assertEquals("Copy \u00b7 Boarding Pass \u00b7 3 Jan", line(29, lead = "Copy"))
    }
}
