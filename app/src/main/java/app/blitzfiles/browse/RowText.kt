package app.blitzfiles.browse

import android.content.Context
import android.graphics.Path
import android.icu.text.BreakIterator
import android.text.BoringLayout
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.Formatter
import android.util.TypedValue
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.cleanup.isBest
import app.blitzfiles.core.DOT
import app.blitzfiles.core.Dates
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.Line
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.originName
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.dp
import app.blitzfiles.search.Highlight
import app.blitzfiles.search.NativeSearch
import app.blitzfiles.search.Origins
import app.blitzfiles.similar.Part
import app.blitzfiles.similar.Titles
import app.blitzfiles.similar.joined
import app.blitzfiles.similar.titleLine
import kotlin.math.ceil

/** How far apart the two strikes of a bold letter are, dp. */
private const val BOLD_SHIFT = 0.5f
/** In text sizes: a line's room, how far down its baseline is, and a cell's two lines. */
private const val LINE_ROOM = 1.5f
private const val NAME_DOWN = 1.15f
private const val DETAIL_DOWN = 1.1f
private const val CELL_LINES_ROOM = 2.8f

/**
 * In text sizes: the least a cut title is given before something else on its line goes, about a
 * dozen letters.
 */
private const val LEAST_TITLE = 8

private const val SLASH = '/'.code.toByte()
/** The narrowest a grid column may be, and how far the list is held in from the sides for one. */
private const val COLUMN_DP = 80
private const val GRID_SIDE_DP = 12

/**
 * The grid's padding at each side. With a cell's own 4dp, pictures are 16dp from the edges, like
 * everything else.
 */
fun Context.gridSide() = dp(GRID_SIDE_DP)

/**
 * Grid columns for a list [width] pixels wide: four on a phone held upright, more when wider.
 * Large text takes fewer, so that names keep their words whole.
 */
fun Context.gridColumns(width: Int): Int {
    val text = resources.configuration.fontScale
    val least = if (text >= 1.7f) 2 else 3
    val column = if (text >= 1.7f) COLUMN_DP * 2 else if (text >= 1.3f) COLUMN_DP * 4 / 3
        else COLUMN_DP
    return maxOf(least, (width - gridSide() * 2) / dp(column))
}

/** The width of one cell of a list [width] pixels wide. */
fun Context.gridCell(width: Int) = (width - gridSide() * 2) / gridColumns(width)

/** Sizes shared by every row. They depend only on density and font size. */
class RowMetrics(private val context: Context) {
    private fun sp(value: Float) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, value, context.resources.displayMetrics)

    val nameSize = sp(Style.BODY)
    val detailSize = sp(Style.DETAIL)
    val side = context.dp(Space.EDGE)
    /** The thread through the marks, and the line between two rows. */
    val wire = context.dp(Style.WIRE)
    val line = maxOf(1, context.dp(Style.LINE))
    val cell = context.dp(Space.PICTURE)
    val gap = context.dp(Space.PICTURE_GAP)
    val textLeft = side + cell + gap

    /** Room for the two lines, including scripts taller than Latin. */
    private val textHeight = ceil((nameSize + detailSize) * LINE_ROOM).toInt()
    val height = maxOf(context.dp(Space.ROW), textHeight + context.dp(Space.MID))
    private val top = (height - textHeight) / 2
    val nameBaseline = top + nameSize * NAME_DOWN
    val detailBaseline = top + nameSize * LINE_ROOM + detailSize * DETAIL_DOWN
    /** How far apart the two strikes of a matched letter are, which makes it bold. */
    val bold = context.resources.displayMetrics.density * BOLD_SHIFT

    fun textWidth(rowWidth: Int) = maxOf(1, rowWidth - textLeft - side)

    /** A grid cell is a square picture with the name under it. */
    val cellNameSize = sp(Style.DETAIL)
    val cellPad = context.dp(Space.TIGHT)
    fun cellSide(cellWidth: Int) = maxOf(1, cellWidth - cellPad * 2)
    fun cellHeight(cellWidth: Int) = cellSide(cellWidth) + cellPad * 3 + ceil(cellNameSize * CELL_LINES_ROOM).toInt()
    fun cellBaseline(cellWidth: Int) = cellPad * 2 + cellSide(cellWidth) + cellNameSize * DETAIL_DOWN
}

/**
 * Everything a row draws that costs time to work out. Immutable, so it can be made on any thread.
 */
class RowText(
    val listing: Listing,
    val position: Int,
    /** Width of the whole row that this was laid out for. */
    val width: Int,
    val name: String,
    val icon: Int,
    val nameLayout: Layout,
    val ranges: IntArray,
    /** The highlight behind the matched letters, in [nameLayout]'s coordinates. */
    val mark: Path?,
    val size: Long,
    val modified: Long,
    /** How many things a folder holds by the index, or -1. */
    val held: Int,
    val detail: String,
    val detailLayout: Layout?,
    /** The file to take a thumbnail from, for images and videos. */
    val thumbPath: String?,
    /** What stands for it without a picture, ready to draw. */
    val tile: android.graphics.Bitmap,
    /** Laid out as a grid cell. */
    val grid: Boolean,
    /** The line of the file that has the word, and the highlight in [detailLayout]. */
    val line: Line?,
    val detailMark: Path?,
    /** A document's title, which [detail] shows, and what TalkBack reads after the name. */
    val title: String?,
    /** All that the second line has besides it, for TalkBack. */
    val said: String,
) {
    fun samePath(other: Listing, i: Int): Boolean =
        listing.dir.contentEquals(other.dir) && other.list.sameEntry(i, listing.list, position)

    /** Whether a row showing [other] already looks like this. */
    fun looksLike(other: RowText): Boolean =
        width == other.width && grid == other.grid && detail == other.detail && title == other.title &&
            ranges.contentEquals(other.ranges) &&
            samePath(other.listing, other.position)
}

/** Makes [RowText]s. Each thread needs its own. */
/** Names with all the letters, digits and punctuation that file names mostly use. */
private val WARM = arrayOf(
    "Report 1.pdf", "abcdefghijklm.jpg", "nopqrstuvwxyz.png", "ABCDEFGHIJKLM.mp4",
    "NOPQRSTUVWXYZ.docx", "IMG_20250131-235959 (2).xlsx", "Screenshot [final] & more's #4.zip",
)

class RowFactory(
    private val context: Context, private val root: ByteArray, val art: TypeArt,
) {
    val metrics = RowMetrics(context)
    private val namePaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        textSize = metrics.nameSize
        typeface = Style.REGULAR
        color = context.getColor(R.color.ink)
    }
    private val detailPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        textSize = metrics.detailSize
        fontFeatureSettings = "tnum"
        color = context.getColor(R.color.ink_soft)
    }
    private val cellPaint by lazy(LazyThreadSafetyMode.NONE) {
        TextPaint(namePaint).apply { textSize = metrics.cellNameSize }
    }
    private val dates = Dates()

    /** Where [prepare]'s time went: the name's layout, the second line and the mark. */
    private var nameNs = 0L
    private var detailNs = 0L
    private var markNs = 0L

    fun parts(): String {
        fun ms(ns: Long) = "%.1f".format(java.util.Locale.ROOT, ns / 1e6)
        return "nameText=${ms(nameNs)} detailText=${ms(detailNs)} markArt=${ms(markNs)}"
    }

    /** Lays out and formats a sample of everything a first folder needs. */
    fun warm(listWidth: Int, grid: Boolean) {
        if (grid) {
            val side = metrics.cellSide(context.gridCell(listWidth))
            for (name in WARM) cellLayout(name, side)
        }
        val width = metrics.textWidth(listWidth)
        dates.day(System.currentTimeMillis() / 1000)
        dates.day(0)
        context.resources.getQuantityString(R.plurals.items, 2, 2)
        val size = android.text.format.Formatter.formatShortFileSize(context, 1_234_567)
        // Every letter and mark that names are made of, in the face, size and width the rows
        // use, so that the first folder finds its glyphs made. A line that fits and one that
        // is cut short go different ways.
        for (name in WARM) {
            layout(name, namePaint, width)
            layout(name.repeat(3), namePaint, width)
        }
        layout("$size${DOT}3 Jan 2025", detailPaint, width)
        art.of(ICON_FOLDER, "", false)
        for (name in arrayOf("a.pdf", "a.jpg", "a.png", "a.mp4", "a.mp3", "a.docx", "a.xlsx",
            "a.txt", "a.apk", "a.zip", "a")) {
            art.of(iconFor(name), name, false)
        }
    }

    private val internalStorage = context.getString(R.string.internal_storage)

    /** Row [i] of [listing]. Returns [old], or reuses its parts, where they still apply. */
    fun row(listing: Listing, i: Int, width: Int, old: RowText?, grid: Boolean): RowText {
        val size = listing.size(i)
        val modified = listing.modified(i)
        val line = listing.inside?.takeIf { i >= it.from }?.let { it.lines.get(i - it.from) }
        // A cell has no line for it.
        val title = if (grid) null else Titles.of(listing, i)
        if (old != null && old.listing === listing && old.position == i && old.width == width &&
            old.grid == grid && old.size == size && old.modified == modified &&
            old.line === line && old.title == title) return old

        val same = if (old != null && old.width == width && old.grid == grid &&
            old.samePath(listing, i)) old else null
        val fullPath = listing.dir == null
        val name = same?.name ?: name(listing, i)
        val icon = same?.icon ?: if (listing.list.type(i) == PackedList.DIRECTORY) ICON_FOLDER
            else iconFor(name)
        val textWidth = if (grid) metrics.cellSide(width) else metrics.textWidth(width)
        val paint = if (grid) cellPaint else namePaint
        var from = Perf.now()
        val nameLayout = same?.nameLayout?.takeIf { it.paint === paint }
            ?: if (grid) cellLayout(oneLine(name), textWidth)
            else layout(oneLine(name), paint, textWidth)
        // What the exact search didn't find may match with typos, which the engine marks.
        var ranges = if (!fullPath) Highlight.NONE
            else if (listing.isExtra(i)) NativeSearch.ranges(name.toByteArray(),
                listing.words.joinToString(" ").toByteArray())
            else Highlight.ranges(name, listing.words)
        // A similar name's letters don't line up with what was typed: the whole word is marked.
        if (listing.isSimilar(i)) {
            ranges = Highlight.wholeWords(name, ranges)
        }
        val mark = if (same != null && nameLayout === same.nameLayout &&
            ranges.contentEquals(same.ranges)) same.mark
            else mark(nameLayout, name, ranges, grid)

        nameNs += Perf.now() - from
        from = Perf.now()
        val sorted = listing.sizes?.get(i)
        val held = if (icon == ICON_FOLDER && !grid) held(listing, i) else -1
        val unchanged = same != null && same.size == size && same.modified == modified &&
            same.held == held && same.listing.sizes?.get(same.position) == sorted &&
            same.listing.folderTotals == listing.folderTotals &&
            isBest(listing, i) == isBest(same.listing, same.position) &&
            !listing.isExtra(i) && !same.listing.isExtra(same.position) &&
            !listing.isInside(i) && !same.listing.isInside(same.position) &&
            same.title == title
        val excerpt = line?.let { context.getString(R.string.inside_line, it.page + 1, "") }
        // The second line's parts, where a title may stand in front of them.
        var said = if (unchanged) same!!.said else ""
        val detail = if (unchanged) same!!.detail
            else if (line != null) excerpt + oneLine(line.text)
            else if (listing.isInside(i)) oneLine(parentOf(listing, i))
            else if (isBest(listing, i) && sorted != null) context.getString(R.string.best_line,
                android.text.format.Formatter.formatShortFileSize(context, sorted),
                oneLine(parentOf(listing, i)))
            else if (sorted != null && !listing.isResults && listing.category?.recent != true) {
                context.getString(R.string.size_in_folder,
                    android.text.format.Formatter.formatShortFileSize(context, sorted),
                    oneLine(parentOf(listing, i)))
            } else {
                val copy = listing.alike?.isCopy(listing.path(i)) == true
                val lead = if (copy) context.getString(R.string.copy_mark) else ""
                val parts = if (listing.isResults) found(listing, i, name, size, modified, icon)
                    else if (listing.category?.recent == true)
                        recentParts(listing, i, icon, size, modified)
                    else if (fullPath) listOf(Part(oneLine(parentOf(listing, i)), 0))
                    // Sorted by size, a folder says what it holds.
                    else if (icon == ICON_FOLDER && listing.folderTotals &&
                        listing.order.by == SORT_SIZE) sizeAndDate(ICON_FILE, size, modified)
                    else if (held >= 0) listOf(Part(context.resources.getQuantityString(
                        R.plurals.items, held, held), 0)) + sizeAndDate(icon, size, modified)
                    else sizeAndDate(icon, size, modified)
                said = joined(listOf(Part(lead, 0)) + parts)
                if (title != null) titleLine(oneLine(title), parts, textWidth.toFloat(),
                    metrics.detailSize * LEAST_TITLE, detailPaint::measureText, ::cut, lead)
                else if (listing.isResults) fitFolder(parts, lead, textWidth)
                else said
            }
        val detailLayout = if (unchanged) same!!.detailLayout
            // A cell only says it to TalkBack.
            else if (grid || detail.isEmpty()) null
            else layout(detail, detailPaint, textWidth, atEnd = line != null)
        val detailMark = if (line == null || detailLayout == null) null else mark(detailLayout,
            detail, intArrayOf(excerpt!!.length + line.from, excerpt.length + line.to), false)

        detailNs += Perf.now() - from
        val thumbPath = if (same != null) same.thumbPath else thumbPath(listing, i)
        from = Perf.now()
        val tile = same?.tile ?: art.of(icon, name, grid)
        markNs += Perf.now() - from
        return RowText(listing, i, width, name, icon, nameLayout, ranges, mark, size, modified,
            held, detail, detailLayout, thumbPath, tile, grid,
            line, detailMark, title, said.ifEmpty { detail })
    }

    /**
     * Lays out rows [from] until [to] that aren't already, for a list [listWidth] wide.
     * [previous] lends the layouts of the entries it had too. [wanted] stops the work early.
     */
    fun prepare(
        listing: Listing, from: Int, to: Int, listWidth: Int,
        previous: Listing? = null, grid: Boolean = listing.grid, wanted: () -> Boolean = { true },
    ) {
        val width = if (grid) context.gridCell(listWidth) else listWidth
        nameNs = 0
        detailNs = 0
        markNs = 0
        for (i in maxOf(0, from) until minOf(to, listing.list.count)) {
            if (!wanted()) return
            var old = listing.row(i)
            if (old != null && old.width == width && old.grid == grid) continue
            if (previous != null) {
                var j = 0
                while (j < minOf(to, previous.list.count)) {
                    val candidate = previous.row(j++) ?: continue
                    if (candidate.samePath(listing, i)) {
                        old = candidate
                        break
                    }
                }
            }
            listing.store(row(listing, i, width, old, grid))
        }
    }

    /**
     * How many things folder [i] of a folder's listing holds, as the index in memory has it:
     * storage isn't read. -1 where that can't say.
     */
    private fun held(listing: Listing, i: Int): Int {
        if (listing.dir == null || listing.archive != null) return -1
        return maxOf(-1, NativeCore.indexCountIn(listing.path(i), listing.flags))
    }

    /** Where it came from, and its size. */
    private fun recentParts(
        listing: Listing, i: Int, icon: Int, size: Long, modified: Long,
    ): List<Part> {
        val list = listing.list
        val path = String(list.bytes, list.start(i), list.end(i) - list.start(i), Charsets.UTF_8)
        val from = Part(context.originName(path, String(root, Charsets.UTF_8)), 1)
        if (size < 0 || icon == ICON_FOLDER) return listOf(from)
        return listOf(from,
            Part(android.text.format.Formatter.formatShortFileSize(context, size), 0))
    }

    private fun name(listing: Listing, i: Int): String {
        val list = listing.list
        val end = list.end(i)
        var start = list.start(i)
        // Search results and categories are full paths.
        if (listing.dir == null) {
            var at = end - 1
            while (at >= start && list.bytes[at] != SLASH) at--
            start = at + 1
        }
        return String(list.bytes, start, end - start, Charsets.UTF_8)
    }

    /** A name may hold line breaks. Replaced one for one, so match positions still hold. */
    private fun oneLine(text: String): String {
        if (text.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }) return text
        return String(CharArray(text.length) {
            val c = text[it]
            if (c.isISOControl() || c == '\u2028' || c == '\u2029') ' ' else c
        })
    }

    /**
     * Text that fits needs no line breaking or ellipsis. BoringLayout takes such text if it reads
     * left to right throughout, Devanagari included; Arabic, emoji and the rest go the long way.
     */
    private fun layout(
        text: String, paint: TextPaint, width: Int, atEnd: Boolean = false,
    ): Layout {
        val simple = BoringLayout.isBoring(text, paint)
        if (simple != null && simple.width <= width) {
            return BoringLayout.make(
                text, paint, width, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, simple, true)
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setMaxLines(1)
            .setEllipsize(
                if (atEnd) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE)
            .build()
    }

    /** A cell's name, centred on two lines at most. */
    private fun cellLayout(name: String, width: Int): Layout {
        val clusters = if (name.all { it.code < 128 }) null
            else BreakIterator.getCharacterInstance().apply { setText(name) }
        val shown = CellName.of(name, { cellPaint.measureText(it) <= width },
            { clusters?.isBoundary(it) ?: true },
            { cellPaint.measureText(it) >= width * 0.6f }).text
        return StaticLayout.Builder.obtain(shown, 0, shown.length, cellPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .build()
    }

    private fun mark(layout: Layout, name: String, ranges: IntArray, grid: Boolean): Path? {
        if (ranges.isEmpty()) return null
        // A highlight can't cover part of a cluster, such as a Devanagari vowel sign.
        // In ASCII every character is a cluster of its own.
        val clusters = if (name.all { it.code < 128 }) null
            else BreakIterator.getCharacterInstance().apply { setText(name) }
        val cell = if (grid) CellName(name, layout.text.toString()) else null
        val hiddenFrom = if (grid) 0 else layout.getEllipsisStart(0)
        val hiddenTo = if (grid) 0 else hiddenFrom + layout.getEllipsisCount(0)
        val all = Path()
        val one = Path()
        for (r in ranges.indices step 2) {
            var start = ranges[r]
            var end = ranges[r + 1]
            if (clusters != null) {
                if (!clusters.isBoundary(start)) start = maxOf(0, clusters.preceding(start))
                if (!clusters.isBoundary(end)) end = clusters.following(end)
            }
            // A match in the hidden middle is marked on the ellipsis.
            if (start < hiddenTo && end > hiddenFrom) {
                start = minOf(start, hiddenFrom)
                end = maxOf(end, hiddenFrom + 1)
            }
            if (layout is BoringLayout) {
                // One left-to-right run, so the advances up to each end are the positions.
                val text = layout.text
                fun x(at: Int) =
                    layout.paint.getRunAdvance(text, 0, text.length, 0, text.length, false, at)
                all.addRect(x(start), 0f, x(end), layout.height.toFloat(), Path.Direction.CW)
            } else {
                if (cell != null) {
                    end = cell.shown(end - 1) + 1
                    start = cell.shown(start)
                }
                layout.getSelectionPath(start, end, one)
                all.addPath(one)
            }
        }
        return all
    }

    /** The folder holding the full path [i], relative to the storage root. */
    private fun parentOf(listing: Listing, i: Int): String {
        val list = listing.list
        val start = list.start(i)
        var slash = list.end(i) - 1
        while (slash > start && list.bytes[slash] != SLASH) slash--
        if (Volumes.list.isNotEmpty()) {
            Volumes.shortFolder(String(list.bytes, start, slash - start, Charsets.UTF_8))?.let { return it }
        }
        val from = start + root.size + 1
        return if (slash <= from) internalStorage
        else String(list.bytes, from, slash - from, Charsets.UTF_8)
    }

    private fun sizeAndDate(icon: Int, size: Long, modified: Long): List<Part> {
        // Both "not loaded" and "failed" are negative.
        if (size < 0) return emptyList()
        val day = Part(dates.day(modified), 1)
        return if (icon == ICON_FOLDER) listOf(day)
        else listOf(Part(Formatter.formatShortFileSize(context, size), 0), day)
    }

    /** A search result's folder, then size and date. */
    private fun found(
        listing: Listing, i: Int, name: String, size: Long, modified: Long, icon: Int,
    ): List<Part> {
        // Where it was downloaded from takes the folder's place, if that is why it is here.
        val from = if (!listing.isExtra(i)) null else Origins.from(
            String(listing.path(i), Charsets.UTF_8), name, listing.words.joinToString(" "))
        val folder = from?.let { context.getString(R.string.from_origin, oneLine(it)) }
            ?: oneLine(parentOf(listing, i))
        return listOf(Part(folder, 2)) + sizeAndDate(icon, size, modified)
    }

    /** A result's line without a title: only the folder is shortened to fit. */
    private fun fitFolder(parts: List<Part>, lead: String, width: Int): String {
        val before = if (lead.isEmpty()) "" else "$lead$DOT"
        val rest = joined(parts.drop(1)).let { if (it.isEmpty()) "" else "$DOT$it" }
        val folder = parts[0].text
        if (rest.isEmpty()) return before + folder
        val room = width - detailPaint.measureText(before) - detailPaint.measureText(rest)
        return before + cut(folder, room, TextUtils.TruncateAt.MIDDLE) + rest
    }

    private fun cut(text: String, room: Float) = cut(text, room, TextUtils.TruncateAt.END)

    private fun cut(text: String, room: Float, at: TextUtils.TruncateAt) =
        TextUtils.ellipsize(text, detailPaint, room, at).toString()


}

/** Whether a file called [name] is shown by a picture of it: photos, videos and PDFs. */
fun hasPreview(name: String) = iconFor(name).let { it == ICON_IMAGE || it == ICON_VIDEO || it == ICON_PDF }

/** The path of entry [i] if it is a picture or video, which gets a thumbnail. */
fun thumbPath(listing: Listing, i: Int): String? {
    if (listing.list.type(i) == PackedList.DIRECTORY || listing.archive != null) return null
    val bytes = listing.path(i)
    val path = String(bytes, Charsets.UTF_8)
    if (!hasPreview(path.substringAfterLast('/'))) return null
    // File takes a String, so a name that isn't valid UTF-8 keeps its icon.
    return path.takeIf { it.toByteArray(Charsets.UTF_8).contentEquals(bytes) }
}
