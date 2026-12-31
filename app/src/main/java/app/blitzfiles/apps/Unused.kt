package app.blitzfiles.apps

import java.time.Instant
import java.time.ZoneId

// What counts as unused, in what order, and what it adds up to. Nothing here needs Android.

/** An app before this can't have been used: Android writes zero, or nearly, for never. 2009. */
private const val EARLIEST_USE = 1_230_768_000_000L
/** No size could be read. */
const val NO_SIZE = -1L

/** How long without use makes an app unused. Six months unless another is chosen. */
enum class Period(val months: Int) {
    QUARTER(3), HALF(6), YEAR(12);

    /** Whatever was last used, or installed, before this has gone unused for the period. */
    fun cutoff(now: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(now).atZone(zone).minusMonths(months.toLong()).toInstant()
            .toEpochMilli()

    companion object {
        val DEFAULT = HALF
        fun of(months: Int) = entries.firstOrNull { it.months == months } ?: DEFAULT
    }
}

/** Times in ms. [lastUsed] is 0 where Android has no record, [bytes] is app and data. */
data class InstalledApp(
    val name: String,
    val label: String,
    val installed: Long,
    val lastUsed: Long,
    val bytes: Long = NO_SIZE,
)

/** The latest of the times that usage buckets give, or 0 where none says it was ever used. */
fun latestUse(times: LongArray): Long = times.filter { it >= EARLIEST_USE }.maxOrNull() ?: 0

/**
 * [unused] have a record of last being used before the period; [unrecorded] have no record at
 * all, so whether they are unused isn't known. An app installed within the period is neither.
 */
class Split(val unused: List<InstalledApp>, val unrecorded: List<InstalledApp>) {
    /** What the unused ones take together, without the unrecorded. */
    val bytes get() = unused.sumOf { maxOf(0, it.bytes) }
}

private val biggestFirst = compareByDescending<InstalledApp> { it.bytes }
    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
    .thenBy { it.name }

fun split(apps: List<InstalledApp>, cutoff: Long): Split {
    val old = apps.filter { it.installed < cutoff }
    return Split(
        old.filter { it.lastUsed != 0L && it.lastUsed < cutoff }.sortedWith(biggestFirst),
        old.filter { it.lastUsed == 0L }.sortedWith(biggestFirst))
}
