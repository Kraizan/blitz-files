package app.blitzfiles.collections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

private const val MINUTE = 60_000L

class SuggestTest {
    private val answers = Answers()

    private fun file(name: String, size: Long = name.hashCode().toLong(), time: Long = size + 1) =
        SuggestedFile("/s/$name".toByteArray(), size, time)

    private fun files(vararg names: String) = names.map { file(it) }

    private fun series(vararg names: String) = Suggestion(Source.SERIES, "", "Rent", files(*names))
    private fun series(files: List<SuggestedFile>) = Suggestion(Source.SERIES, "", "Rent", files)
    private fun add(vararg names: String, to: String = "rent") =
        Suggestion(Source.ADD, to, "Rent", files(*names))
    private fun search(query: String, vararg names: String) =
        Suggestion(Source.SEARCH, query, query, files(*names))

    private fun reject(suggestion: Suggestion) = answers.add(suggestion, true)

    /** As after a restart or an update: written, and read by a new one. */
    private fun reloaded(): Answers {
        val bytes = ByteArrayOutputStream()
        answers.write(DataOutputStream(bytes))
        return Answers().also {
            assertTrue(it.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray()))))
        }
    }

    @Test
    fun aSuggestionNeedsThreeFiles() {
        assertNull(answers.admit(series("a", "b")))
        assertNotNull(answers.admit(series("a", "b", "c")))
    }

    @Test
    fun anAnswerAlsoTakesAwayTheSameOneWorkedOutAgain() {
        val offered = series("a", "b", "c")
        val remade = series("a", "b", "c")
        val other = series("x", "y", "z")
        reject(offered)
        val now = listOf(remade, other)
        val left = answers.choose(now, now).single()
        assertEquals("/s/x", String(left.files[0].path))
    }

    @Test
    fun aRejectionOutlivesARestartAndKeepsNoNames() {
        reject(series("salary.pdf", "b", "c"))
        assertNull(reloaded().admit(series("salary.pdf", "b", "c")))
        val bytes = ByteArrayOutputStream().also { answers.write(DataOutputStream(it)) }
        assertTrue("salary" !in bytes.toString("ISO-8859-1"))
    }

    @Test
    fun itDoesNotComeBackWithMoreFilesFewerOrRegrouped() {
        reject(series("a", "b", "c", "d"))
        assertNull(answers.admit(series("a", "b", "c", "d", "e", "f", "g", "h", "i")))
        // What was added is part of it now, so it stays away when the first ones have gone.
        assertNull(reloaded().admit(series("e", "f", "g")))
        assertNull(answers.admit(series("a", "b", "x")))
        // Another name makes it no other.
        assertNull(answers.admit(Suggestion(Source.SERIES, "", "Other name", files("a", "b", "c"))))
        assertNotNull(answers.admit(series("x", "y", "z")))
    }

    @Test
    fun itFollowsFilesThatAreRenamedMovedOrSavedAgain() {
        val had = listOf(file("a", 10, 1), file("b", 20, 2), file("c", 30, 3))
        reject(series(had))
        val renamed = listOf(file("new-a", 10, 1), file("new-b", 20, 2), file("new-c", 30, 3))
        assertNull(answers.admit(series(renamed)))
        // The new paths are remembered, so saving them again changes nothing.
        val saved = listOf(file("new-a", 11, 9), file("new-b", 21, 9), file("new-c", 31, 9))
        assertNull(reloaded().admit(series(saved)))
        // Downloaded again elsewhere: the name and size.
        val copies = listOf(file("d/a", 10, 50), file("d/b", 20, 50), file("d/c", 30, 50))
        assertNull(answers.admit(series(copies)))
    }

    @Test
    fun anotherSourceWithMostlyTheSameFilesStaysAway() {
        reject(series("a", "b", "c"))
        assertNull(answers.admit(search("rent", "a", "b", "c")))
        assertNull(answers.admit(search("flat", "a", "b", "x", "y")))
        assertNull(answers.admit(add("a", "b", "c")))
        assertNotNull(answers.admit(search("house", "a", "x", "y", "z")))
        reject(search("tax", "p", "q", "r"))
        assertNull(answers.admit(series("p", "q", "r")))
        reject(add("m", "n", "o", to = "taxes"))
        assertNull(answers.admit(series("m", "n", "o")))
    }

    @Test
    fun aRejectedSearchStaysAwayHoweverItIsSpelled() {
        reject(search("Rent receipt", "a", "b", "c"))
        val kept = reloaded()
        for (query in listOf("rent receipt", "  RENT   Receipt ", "receipt rent", "rent-receipt")) {
            assertNull(query, kept.admit(search(query, "x", "y", "z")))
        }
        assertNotNull(kept.admit(search("rent agreement", "m", "n", "o")))
    }

    @Test
    fun filesTurnedDownForACollectionAreNotOfferedToItAgain() {
        reject(add("a", "b", "c"))
        assertNull(answers.admit(add("a", "b", "c", "d", "e")))
        val next = reloaded().admit(add("a", "b", "c", "d", "e", "f"))!!
        assertEquals(listOf("/s/d", "/s/e", "/s/f"), next.files.map { String(it.path) })
        // Renamed, they are still the same files.
        val renamed = listOf("a", "b", "c").map { file("z$it", it.hashCode().toLong()) }
        assertNull(answers.admit(Suggestion(Source.ADD, "rent", "Rent", renamed)))
    }

    @Test
    fun afterTwoRefusalsNothingMoreIsOfferedToThatCollection() {
        reject(add("a", "b", "c"))
        reject(add("d", "e", "f"))
        assertNull(answers.admit(add("g", "h", "i")))
        assertNotNull(answers.admit(add("g", "h", "i", to = "other")))
    }

    @Test
    fun whatWasAcceptedIsNotOfferedAgainAndAnUndoneAnswerIsForgotten() {
        answers.add(series("a", "b", "c"), false)
        assertNull(answers.admit(series("a", "b", "c")))
        val answer = reject(series("d", "e", "f"))
        answers.remove(answer)
        assertNotNull(reloaded().admit(series("d", "e", "f")))
    }

    @Test
    fun oneSetOfFilesIsOfferedOnceAndKeepsItsDays() {
        val first = answers.choose(listOf(search("rent", "a", "b", "c"), series("a", "b", "c")),
            emptyList())
        assertEquals(listOf(Source.SERIES), first.map { it.source })
        shownOn(first, 5)
        val next = answers.choose(listOf(series("a", "b", "c", "d")), first).single()
        assertEquals(1, next.days)
    }

    @Test
    fun homeHoldsThreeAndLetsGoOfTheUnanswered() {
        val all = listOf("a", "b", "c", "d").map { series("${it}1", "${it}2", "${it}3") }
        assertEquals(all.take(3), onHome(all, 1))
        for (day in 1L..7L) assertTrue(shownOn(onHome(all, day), day))
        // Still there on the last day, then the next takes its place.
        assertEquals(all.take(3), onHome(all, 7))
        assertEquals(listOf(all[3]), onHome(all, 8))
    }

    @Test
    fun aDamagedFileIsSaidToBeAndKeepsWhatWasWhole() {
        reject(series("a", "b", "c"))
        reject(series("d", "e", "f"))
        val bytes = ByteArrayOutputStream().also { answers.write(DataOutputStream(it)) }.toByteArray()
        val read = Answers()
        val whole = read.read(DataInputStream(ByteArrayInputStream(bytes.copyOf(bytes.size - 3))))
        assertTrue(!whole)
        assertEquals(1, read.all.size)
    }

    @Test
    fun aSearchIsOfferedFromTheThirdSeparateTime() {
        val history = SearchHistory()
        assertTrue(history.record("Rent", 0))
        // Coming back to its results is not another time.
        assertTrue(!history.record("rent ", MINUTE))
        history.record("RENT", 20 * MINUTE)
        assertTrue(history.repeated(20 * MINUTE).isEmpty())
        history.record("rent", 40 * MINUTE)
        assertEquals(listOf("rent"), history.repeated(40 * MINUTE).map { it.query })
        assertTrue(!history.record("ab", 0))

        val bytes = ByteArrayOutputStream().also { history.write(DataOutputStream(it)) }
        val read = SearchHistory()
        read.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        assertEquals(1, read.repeated(40 * MINUTE).size)
        assertTrue(read.repeated(100L * 24 * 60 * MINUTE).isEmpty())
    }
}
