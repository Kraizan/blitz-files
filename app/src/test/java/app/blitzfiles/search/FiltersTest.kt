package app.blitzfiles.search

import app.blitzfiles.R
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val NONE = SearchFilters.NONE
/** A Thursday. */
private val TODAY = LocalDate.of(2026, 12, 31)

class FiltersTest {
    private fun seconds(year: Int, month: Int, day: Int) =
        LocalDate.of(year, month, day).atStartOfDay().toEpochSecond(ZoneOffset.UTC)

    private fun bounds(filters: SearchFilters) =
        filters.bounds(TODAY, ZoneOffset.UTC, DayOfWeek.MONDAY)

    @Test
    fun kindsAndPlacesWidenEachOtherAndToggleOff() {
        val filters = NONE.toggle(Kind.IMAGES).toggle(Kind.PDF).toggle(SourceFolder.CAMERA)
            .toggle(SourceFolder.DOWNLOADS).toggleVolume("/storage/A")
        assertEquals(1 or 64, filters.types)
        assertTrue(filters.has(Kind.PDF) && filters.has(Kind.IMAGES) && filters.placed)
        assertEquals(5, filters.count)
        assertEquals(NONE, filters.toggle(Kind.IMAGES).toggle(Kind.PDF).toggle(SourceFolder.CAMERA)
            .toggle(SourceFolder.DOWNLOADS).toggleVolume("/storage/A"))
    }

    @Test
    fun oneDateAndOneSizeAtATime() {
        val filters = NONE.withDate(DateChoice.TODAY).withDate(DateChoice.YEAR)
            .withSize(SizeChoice.SMALL).withSize(SizeChoice.LARGE)
        assertEquals(DateChoice.YEAR, filters.date)
        assertEquals(SizeChoice.LARGE, filters.size)
        assertEquals(2, filters.count)
    }

    @Test
    fun theOrderAloneAndAnOpenCustomRangeFilterNothing() {
        for (filters in listOf(NONE.copy(order = ResultOrder.LARGEST),
            NONE.withDate(DateChoice.CUSTOM), NONE.withSize(SizeChoice.CUSTOM))) {
            assertFalse(filters.active)
            assertEquals(0, bounds(filters).size)
        }
    }

    @Test
    fun datesStartWhereTheyShould() {
        val least = Long.MAX_VALUE
        fun since(choice: DateChoice) = bounds(NONE.withDate(choice))
        assertArrayEquals(longArrayOf(seconds(2026, 12, 31), least, 0, least), since(DateChoice.TODAY))
        assertEquals(seconds(2026, 12, 28), since(DateChoice.WEEK)[0])
        assertEquals(seconds(2026, 12, 1), since(DateChoice.MONTH)[0])
        assertEquals(seconds(2026, 1, 1), since(DateChoice.YEAR)[0])
    }

    @Test
    fun customRangesCountBothEndsEitherWayRound() {
        val from = LocalDate.of(2026, 3, 1).toEpochDay()
        val to = LocalDate.of(2026, 3, 2).toEpochDay()
        for (filters in listOf(NONE.copy(date = DateChoice.CUSTOM, fromDay = from, toDay = to),
            NONE.copy(date = DateChoice.CUSTOM, fromDay = to, toDay = from))) {
            val found = bounds(filters)
            assertEquals(seconds(2026, 3, 1), found[0])
            assertEquals(seconds(2026, 3, 3), found[1])
        }
        val sizes = bounds(NONE.copy(size = SizeChoice.CUSTOM, least = 50, most = 10))
        assertEquals(listOf(10L, 51L), sizes.drop(2))
    }

    @Test
    fun theSizeChoicesMeetWithoutOverlapping() {
        fun sizes(choice: SizeChoice) = bounds(NONE.withSize(choice)).drop(2)
        assertEquals(listOf(0L, MEGABYTE), sizes(SizeChoice.SMALL))
        assertEquals(listOf(MEGABYTE, 100 * MEGABYTE + 1), sizes(SizeChoice.MEDIUM))
        assertEquals(listOf(100 * MEGABYTE + 1, Long.MAX_VALUE), sizes(SizeChoice.LARGE))
    }

    @Test
    fun sourcesAreLookedForOnEveryStorage() {
        val paths = String(NONE.toggle(SourceFolder.DOWNLOADS).toggleVolume("/storage/B")
            .copy(folder = "/s/x").paths(listOf("/s", "/storage/A")))
        assertEquals(listOf("/s/Download", "/storage/A/Download", "/storage/B", "/s/x", ""),
            paths.split('\u0000'))
        assertEquals(0, NONE.toggle(Kind.PDF).paths(listOf("/s")).size)
    }

    @Test
    fun savingKeepsEverything() {
        val filters = SearchFilters(65, DateChoice.CUSTOM, 20_000, NO_DAY, SizeChoice.CUSTOM, 5, 9,
            3, listOf("/storage/A", "/storage/B"), "/s/My folder", ResultOrder.NEWEST)
        assertEquals(filters, SearchFilters.restore(filters.save()))
        assertEquals(NONE, SearchFilters.restore(NONE.save()))
        assertEquals(NONE, SearchFilters.restore(null))
    }

    private fun row(filters: SearchFilters) = rowChips(filters) { "Card" }

    @Test
    fun theRowStartsWithTheQuickKinds() {
        val chips = row(NONE.toggle(Kind.VIDEOS))
        assertEquals(listOf(R.string.pdf, R.string.images, R.string.videos, R.string.documents),
            chips.map { it.label })
        assertEquals(listOf(false, false, true, false), chips.map { it.on })
        assertEquals(NONE, chips[2].next)
    }

    @Test
    fun otherFiltersThatAreOnComeFirstAndATapTurnsThemOff() {
        val filters = NONE.toggle(Kind.AUDIO).withDate(DateChoice.WEEK).toggleVolume("/storage/A")
        val chips = row(filters)
        assertEquals(listOf(R.string.audio, R.string.this_week, 0, R.string.pdf), chips.take(4).map { it.label })
        assertEquals("Card", chips[2].name)
        assertTrue(chips.take(3).all { it.on })
        assertEquals(filters.toggle(Kind.AUDIO), chips[0].next)
        assertEquals(filters.withDate(DateChoice.ANY), chips[1].next)
    }

    @Test
    fun chipsThatDoNotFitAreDroppedFromTheEnd() {
        val widths = intArrayOf(50, 80, 80, 100)
        assertEquals(4, fitting(widths, 366, 40, 4))
        assertEquals(3, fitting(widths, 365, 40, 4))
        // None is passed over for a narrower one.
        assertEquals(1, fitting(intArrayOf(50, 300, 10), 200, 40, 4))
        assertEquals(0, fitting(widths, 40, 40, 4))
    }

    @Test
    fun chipsFillTheRowToAnEqualMargin() {
        val widths = intArrayOf(50, 80, 81)
        val wider = stretched(widths, 300, 40, 4, 32)
        assertEquals(300, 40 + wider.sum() + 4 * wider.size)
        assertTrue(wider.indices.all { wider[it] - widths[it] in 12..13 })
        // Not across a wide window.
        assertArrayEquals(widths, stretched(widths, 800, 40, 4, 32))
        assertArrayEquals(intArrayOf(), stretched(intArrayOf(), 300, 40, 4, 32))
    }
}
