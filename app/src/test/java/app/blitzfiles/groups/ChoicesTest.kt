package app.blitzfiles.groups

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ChoicesTest {
    private fun file(name: String, size: Long) = Member(name.toByteArray(), size, size * 10)

    private fun found(key: String, vararg sizes: Long) =
        FoundGroup(key, key.substringAfter(':'), sizes.map { file("/s/$it.pdf", it) })

    private fun show(found: List<FoundGroup>, choices: Choices) =
        shownGroups(found, choices).map { g ->
            Triple(g.name, g.members.map { it.size }.sorted(), g.hidden)
        }

    private fun again(choices: Choices): Choices {
        val out = ByteArrayOutputStream()
        choices.write(out)
        return Choices.read(ByteArrayInputStream(out.toByteArray()))
    }

    @Test
    fun keptAcrossRecomputing() {
        val choices = Choices()
        val first = listOf(found("w:bank", 1, 2, 3), found("w:tax", 4, 5, 6))
        choices.record("w:bank").renamed = "My bank"
        choices.record("w:bank").removed.add("2:20")
        show(first, choices)
        val expected = listOf(Triple("tax", listOf(4L, 5L, 6L), false),
            Triple("My bank", listOf(1L, 3L), false))
        assertEquals(expected, show(first, again(choices)))

        // The word changes, the files mostly don't: the choice stays.
        val renamed = listOf(found("w:banco", 1, 2, 3, 7), first[1])
        assertEquals(Triple("My bank", listOf(1L, 3L, 7L), false), show(renamed, again(choices))[0])

        choices.record("w:tax").into = "w:bank"
        assertEquals(listOf(Triple("My bank", listOf(1L, 3L, 4L, 5L, 6L), false)),
            show(first, again(choices)))
        choices.record("w:tax").into = null
        choices.record("w:tax").hidden = true
        assertEquals(true, show(first, again(choices))[0].third)
    }

    @Test
    fun mergingBothWaysDoesNotHang() {
        val choices = Choices()
        choices.record("w:a").into = "w:b"
        choices.record("w:b").into = "w:a"
        assertTrue(shownGroups(listOf(found("w:a", 1), found("w:b", 2)), choices).isNotEmpty())
    }

    @Test
    fun openingBringsForward() {
        val choices = Choices()
        choices.record("w:old").opened = 1000
        val shown = shownGroups(listOf(found("w:new", 9), found("w:old", 1)), choices)
        assertEquals(listOf("old", "new"), shown.map { it.name })
    }

    @Test
    fun savedSearches() {
        val choices = Choices()
        choices.saved.add(SavedSearch("s:1", "Big PDFs", "bill", "64"))
        val read = again(choices).saved.single()
        assertEquals("Big PDFs" to "bill", read.name to read.query)
    }

    @Test
    fun readsWhatTheEngineGives() {
        fun number(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
        fun long(n: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n).array()
        fun text(s: String) = number(s.toByteArray().size) + s.toByteArray()
        val bytes = number(1) + text("w:bill") + text("Bill") + number(1) + text("/a.pdf") +
            long(7) + long(8)
        val group = parseGroups(bytes).single()
        assertEquals("Bill", group.name)
        assertEquals("7:8", group.members.single().id)
        assertTrue(parseGroups(number(-2)).isEmpty())
        assertTrue(parseGroups(bytes.copyOf(bytes.size - 3)).isEmpty())
    }
}
