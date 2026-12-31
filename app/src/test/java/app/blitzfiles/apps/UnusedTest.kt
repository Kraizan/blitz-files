package app.blitzfiles.apps

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class UnusedTest {
    private fun day(year: Int, month: Int, day: Int) =
        LocalDate.of(year, month, day).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

    private val now = day(2026, 12, 31)
    private val cutoff = Period.HALF.cutoff(now, ZoneOffset.UTC)
    private val old = day(2024, 1, 1)

    private fun app(
        name: String, lastUsed: Long, installed: Long = old, bytes: Long = 1, label: String = name,
    ) = InstalledApp(name, label, installed, lastUsed, bytes)

    private fun names(apps: List<InstalledApp>) = apps.map { it.name }

    @Test
    fun periodsCountCalendarMonths() {
        assertEquals(day(2026, 9, 30), Period.QUARTER.cutoff(now, ZoneOffset.UTC))
        assertEquals(day(2026, 6, 30), cutoff)
        assertEquals(day(2025, 12, 31), Period.YEAR.cutoff(now, ZoneOffset.UTC))
    }

    @Test
    fun sixMonthsIsTheDefaultAndAnythingUnknown() {
        assertEquals(Period.HALF, Period.of(6))
        assertEquals(Period.YEAR, Period.of(12))
        assertEquals(Period.HALF, Period.of(7))
    }

    @Test
    fun latestUseIsTheLatestOfAllBuckets() {
        assertEquals(day(2026, 3, 14),
            latestUse(longArrayOf(day(2025, 1, 1), day(2026, 3, 14), 0, day(2025, 8, 1))))
    }

    @Test
    fun timesNearTheEpochAreNoRecord() {
        assertEquals(0, latestUse(longArrayOf(0, 1000, 86_400_000)))
        assertEquals(0, latestUse(longArrayOf()))
    }

    @Test
    fun onlyUseBeforeTheCutoffIsUnused() {
        val split = split(listOf(app("before", cutoff - 1), app("at", cutoff),
            app("lately", now)), cutoff)
        assertEquals(listOf("before"), names(split.unused))
        assertEquals(emptyList<String>(), names(split.unrecorded))
    }

    @Test
    fun installedWithinThePeriodIsNeitherKind() {
        val split = split(listOf(app("new", 0, installed = cutoff),
            app("reinstalled", old, installed = now)), cutoff)
        assertEquals(emptyList<String>(), names(split.unused + split.unrecorded))
    }

    @Test
    fun noRecordStandsApartAndIsNotCounted() {
        val split = split(listOf(app("a", old, bytes = 10), app("b", 0, bytes = 1000)), cutoff)
        assertEquals(listOf("a"), names(split.unused))
        assertEquals(listOf("b"), names(split.unrecorded))
        assertEquals(10, split.bytes)
    }

    @Test
    fun biggestFirstThenByNameUnknownSizeLast() {
        val split = split(listOf(app("x", old, bytes = NO_SIZE), app("small", old, bytes = 5),
            app("p2", old, bytes = 9, label = "beta"), app("p1", old, bytes = 9, label = "Alpha")),
            cutoff)
        assertEquals(listOf("p1", "p2", "small", "x"), names(split.unused))
        assertEquals(23, split.bytes)
    }
}
