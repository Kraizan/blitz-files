package app.blitzfiles.search

import app.blitzfiles.R
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_ARCHIVE
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_SHEET
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.StorageFolders
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** The size units of the filters, as Android writes sizes. */
const val MEGABYTE = 1_000_000L
private const val LARGE = 100 * MEGABYTE
/** A custom date left open. */
const val NO_DAY = Long.MIN_VALUE

/** A kind of file to search for, in the order of the panel. [bit] is the engine's TYPE_ bit. */
enum class Kind(val bit: Int, val label: Int, val icon: Int?) {
    PDF(64, R.string.pdf, ICON_PDF),
    IMAGES(1, R.string.images, ICON_IMAGE),
    VIDEOS(2, R.string.videos, ICON_VIDEO),
    DOCUMENTS(8, R.string.documents, ICON_DOCUMENT),
    SHEETS(128, R.string.sheets, ICON_SHEET),
    AUDIO(4, R.string.audio, ICON_AUDIO),
    APPS(16, R.string.apps, ICON_APK),
    FOLDERS(32, R.string.folders, null),
    ARCHIVES(256, R.string.archives, ICON_ARCHIVE),
}

/** The kinds that always stand in the row above the search field. */
val QUICK_KINDS = listOf(Kind.PDF, Kind.IMAGES, Kind.VIDEOS, Kind.DOCUMENTS)

enum class DateChoice(val label: Int) {
    ANY(R.string.any_date), TODAY(R.string.today), WEEK(R.string.this_week),
    MONTH(R.string.this_month), YEAR(R.string.this_year), CUSTOM(R.string.custom),
}

enum class SizeChoice(val label: Int) {
    ANY(R.string.any_size), SMALL(R.string.size_small), MEDIUM(R.string.size_medium),
    LARGE(R.string.size_large), CUSTOM(R.string.custom),
}

/** A folder that apps keep files in, and where it lies under a storage root. */
enum class SourceFolder(val label: Int, val folders: List<String>) {
    DOWNLOADS(R.string.downloads, listOf(StorageFolders.DOWNLOAD)),
    CAMERA(R.string.camera, listOf(StorageFolders.CAMERA)),
    SCREENSHOTS(R.string.screenshots,
        listOf(StorageFolders.CAMERA_SCREENSHOTS, StorageFolders.PICTURE_SCREENSHOTS)),
    WHATSAPP(R.string.whatsapp, StorageFolders.WHATSAPP_MEDIA),
}

/** The order results come in. The numbers are the engine's. */
enum class ResultOrder(val label: Int) {
    BEST(R.string.best_match), NEWEST(R.string.newest), LARGEST(R.string.largest),
}

/** Which sources exist under any of [roots], as bits by their ordinals. Blocking. */
fun existingSources(roots: List<String>): Int = SourceFolder.entries.sumOf { source ->
    val there = roots.any { root -> source.folders.any { File(root, it).isDirectory } }
    if (there) 1 shl source.ordinal else 0
}

/** Whether the engine would find no word in [query]. */
fun isBlank(query: String) = query.all { it in " \t\n\u000c\r/" }

/**
 * The search filters that are on, and the order of the results. Choices of one group widen each
 * other; groups narrow each other. It never changes: each change makes another.
 */
data class SearchFilters(
    /** The [Kind]s' bits. */
    val types: Int = 0,
    val date: DateChoice = DateChoice.ANY,
    /** A custom range's first and last day, as epoch days, or [NO_DAY]. */
    val fromDay: Long = NO_DAY,
    val toDay: Long = NO_DAY,
    val size: SizeChoice = SizeChoice.ANY,
    /** A custom size's range in bytes: at least [least], and under [most] unless that is 0. */
    val least: Long = 0,
    val most: Long = 0,
    /** The [SourceFolder]s, as bits by their ordinals. */
    val sources: Int = 0,
    /** The roots of the chosen cards and drives. */
    val volumes: List<String> = emptyList(),
    /** A chosen folder, with what is in it. */
    val folder: String? = null,
    val order: ResultOrder = ResultOrder.BEST,
    /** The id of a collection to search inside, which then stands for every other place. */
    val collection: String? = null,
) {
    fun has(kind: Kind) = types and kind.bit != 0

    fun has(source: SourceFolder) = sources and (1 shl source.ordinal) != 0

    fun toggle(kind: Kind) = copy(types = types xor kind.bit)

    fun toggle(source: SourceFolder) = copy(sources = sources xor (1 shl source.ordinal))

    fun toggleVolume(root: String) =
        copy(volumes = if (root in volumes) volumes - root else volumes + root)

    fun withDate(choice: DateChoice) = copy(date = choice, fromDay = NO_DAY, toDay = NO_DAY)

    fun withSize(choice: SizeChoice) = copy(size = choice, least = 0, most = 0)

    /** A custom range with neither end filters nothing. */
    private val dated get() = date != DateChoice.ANY &&
        (date != DateChoice.CUSTOM || fromDay != NO_DAY || toDay != NO_DAY)

    private val sized get() = size != SizeChoice.ANY &&
        (size != SizeChoice.CUSTOM || least > 0 || most > 0)

    /** Whether results are kept to certain places. */
    val placed get() = sources != 0 || volumes.isNotEmpty() || folder != null || collection != null

    /** How many filters are on. */
    val count get() = Integer.bitCount(types) + Integer.bitCount(sources) + volumes.size +
        (if (folder != null) 1 else 0) + (if (collection != null) 1 else 0) + (if (dated) 1 else 0) + (if (sized) 1 else 0)

    /** Whether they narrow anything. The order alone doesn't. */
    val active get() = count > 0

    /**
     * (since, until, least, most) as the engine takes them, times in seconds, or empty if
     * neither time nor size is filtered by. Weeks start on [weekStart].
     */
    fun bounds(today: LocalDate, zone: ZoneId, weekStart: DayOfWeek): LongArray {
        if (!dated && !sized) return LongArray(0)
        var since = Long.MIN_VALUE
        var until = Long.MAX_VALUE
        fun start(day: LocalDate) = day.atStartOfDay(zone).toEpochSecond()
        when (date) {
            DateChoice.ANY -> {}
            DateChoice.TODAY -> since = start(today)
            DateChoice.WEEK -> since = start(today.with(TemporalAdjusters.previousOrSame(weekStart)))
            DateChoice.MONTH -> since = start(today.withDayOfMonth(1))
            DateChoice.YEAR -> since = start(today.withDayOfYear(1))
            DateChoice.CUSTOM -> {
                // Either way round.
                val swapped = fromDay != NO_DAY && toDay != NO_DAY && fromDay > toDay
                val from = if (swapped) toDay else fromDay
                val to = if (swapped) fromDay else toDay
                if (from != NO_DAY) since = start(LocalDate.ofEpochDay(from))
                if (to != NO_DAY) until = start(LocalDate.ofEpochDay(to).plusDays(1))
            }
        }
        var low = 0L
        var high = Long.MAX_VALUE
        when (size) {
            SizeChoice.ANY -> {}
            SizeChoice.SMALL -> high = MEGABYTE
            SizeChoice.MEDIUM -> {
                low = MEGABYTE
                high = LARGE + 1
            }
            SizeChoice.LARGE -> low = LARGE + 1
            SizeChoice.CUSTOM -> {
                val swapped = most in 1 until least
                low = if (swapped) most else least
                val top = if (swapped) least else most
                // Both ends count.
                if (top > 0) high = top + 1
            }
        }
        return longArrayOf(since, until, low, high)
    }

    /**
     * The folders to search inside, each ended by a zero byte, as the engine takes them: empty
     * for everywhere. [roots] are the storage root and the volumes', which may each hold a
     * source.
     */
    fun paths(roots: List<String>, members: List<ByteArray> = emptyList()): ByteArray {
        if (collection != null) return filesOf(members)
        val paths = StringBuilder()
        fun add(path: String) {
            paths.append(path).append('\u0000')
        }
        for (source in SourceFolder.entries) {
            if (!has(source)) continue
            for (root in roots) source.folders.forEach { add("$root/$it") }
        }
        // One that has gone holds nothing, which is what it should find.
        volumes.forEach(::add)
        folder?.let(::add)
        return paths.toString().toByteArray()
    }

    /** A collection's files, as [paths] gives folders; one of none finds nothing. */
    private fun filesOf(members: List<ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (path in members) {
            out.write(path)
            out.write(0)
        }
        if (members.isEmpty()) out.write(byteArrayOf('?'.code.toByte(), 0))
        return out.toByteArray()
    }

    /** As one string, to keep with the activity's state. */
    fun save(): String = (listOf(types.toString(), date.name, fromDay.toString(), toDay.toString(),
        size.name, least.toString(), most.toString(), sources.toString(), order.name,
        folder.orEmpty(), collection.orEmpty()) + volumes).joinToString("\u0000")

    companion object {
        val NONE = SearchFilters()

        fun restore(saved: String?): SearchFilters {
            val parts = saved?.split('\u0000') ?: return NONE
            if (parts.size < 11) return NONE
            return SearchFilters(parts[0].toInt(), DateChoice.valueOf(parts[1]), parts[2].toLong(),
                parts[3].toLong(), SizeChoice.valueOf(parts[4]), parts[5].toLong(),
                parts[6].toLong(), parts[7].toInt(), parts.drop(11), parts[9].ifEmpty { null },
                ResultOrder.valueOf(parts[8]), parts[10].ifEmpty { null })
        }
    }
}
