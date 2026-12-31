package app.blitzfiles.preview

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.provider.MediaStore
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.archive.isArchiveCopy
import app.blitzfiles.core.Dates
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_ARCHIVE
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_KINDS
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_SHEET
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.isWithin
import app.blitzfiles.core.markText
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.parentPath
import app.blitzfiles.core.textOf
import app.blitzfiles.core.walkFiles
import app.blitzfiles.design.Fill
import app.blitzfiles.design.Fonts
import app.blitzfiles.design.Frame
import app.blitzfiles.design.PartView
import app.blitzfiles.design.PartsRow
import app.blitzfiles.design.STICKY
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.drawFolder
import app.blitzfiles.design.gapUnder
import app.blitzfiles.design.listWidth
import app.blitzfiles.design.sheetText
import app.blitzfiles.design.slanted
import app.blitzfiles.design.spPx
import app.blitzfiles.external.isIncomingCopy
import app.blitzfiles.ops.FileActions
import app.blitzfiles.view.pdf.PdfPreviews
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

// Text sizes and line heights, sp.
private const val NAME_SIZE = 18f
private const val NAME_LINE = 24f
private const val TOTAL_SIZE = 44f
private const val TOTAL_LINE = 52f
/** The legend of several items: between its columns, and each line's swatch, dp. */
private const val COLUMN_GAP = 24
private const val SWATCH_WIDE = 10
private const val SWATCH_HIGH = 14
private const val SWATCH_CUT = 7
/** The lean of the cuts between the shares of the bar, dp. */
private const val SPLIT_CUT = 7
/** A folder's drawing in the preview, dp. */
private const val PREVIEW_FOLDER_WIDE = 84
private const val PREVIEW_FOLDER_HIGH = 70

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
/** How often a count still going on is shown. */
private const val EVERY = 200L
/** The most lines of the legend. */
private const val LINES = 4

/**
 * One thing details are of. [size] is -1 if not yet known. [place] is the path to show, or
 * null if nobody knows where it was; [open] whether that place can be gone to. [binned] is set
 * for what is in the recycle bin, whose [place] is where it was.
 */
class Detailed(
    val path: ByteArray, val folder: Boolean, val size: Long,
    val place: ByteArray? = path, val open: Boolean = true, val binned: Binned? = null,
)

/** When something in the recycle bin was deleted, if known, and how to put it back. */
class Binned(val deletedAt: Long?, val restore: () -> Unit)

/**
 * What the Details sheet holds: of one item, its picture or block, name, facts and place; of
 * several, their total and what kinds it is made of. Everything has its room from the start, and
 * what is read off the main thread fills it in. Reading stops once the sheet closes.
 */
class Details(
    private val main: Activity,
    private val root: ByteArray,
    private val files: FileActions,
    private val openFolder: (ByteArray) -> Unit,
    private val say: (CharSequence) -> Unit,
    private val items: List<Detailed>,
    /** The folder on screen holds them, so there is nothing to go to. */
    private val inFolder: Boolean,
    private val close: () -> Unit,
    /** Goes to a file's folder, at the file. Without it only the folder is opened. */
    private val showFile: ((ByteArray) -> Unit)? = null,
    /** What the document calls itself, where its name says nothing. */
    private val title: String? = null,
    /** "More like this", for a document it is offered for. */
    private val moreLike: ((ByteArray) -> Unit)? = null,
) {
    private val closed = AtomicBoolean()
    private var picture: Thumbnails.Want? = null
    private var page: PdfPreviews.Request? = null
    private val large = main.resources.configuration.fontScale >= 1.5f

    val view: View = LinearLayout(main).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        if (items.size == 1) one(this, items[0]) else several(this)
    }

    fun stop() {
        closed.set(true)
        picture?.let(Thumbnails::cancel)
        page?.cancel()
    }

    private fun LinearLayout.put(view: View, above: Int = 0, below: Int = 0, height: Int = WRAP) =
        addView(view, LinearLayout.LayoutParams(MATCH, height).apply {
            topMargin = main.dp(above)
            bottomMargin = main.dp(below)
        })

    private fun label(value: CharSequence) = main.sheetText(value, Style.SMALL, Style.SMALL_LINE, R.color.ink_soft)

    private fun size(bytes: Long) = Formatter.formatShortFileSize(main, bytes)

    /** Runs [work] on a thread of its own: a large folder takes long. */
    private fun read(work: () -> Unit) = Thread(work, "blitz-details").start()

    private fun show(change: () -> Unit) {
        Work.main.post { if (!closed.get() && !main.isDestroyed) change() }
    }

    // One item

    private fun one(column: LinearLayout, item: Detailed) {
        val name = String(nameIn(item.place ?: item.path), Charsets.UTF_8)
        val path = String(item.path, Charsets.UTF_8)
        val kind = if (item.folder) ICON_FOLDER else iconFor(name)
        addPreview(column, item, name, path, kind)
        addName(column, name)
        val facts = addFacts(column, item, name, kind)
        addPlace(column, item)
        readFacts(item, path, kind, facts)
    }

    private fun addPreview(
        column: LinearLayout, item: Detailed, name: String, path: String, kind: Int,
    ) {
        val preview = Preview(main, kind, if (item.folder) "" else markText(name).orEmpty())
        column.addView(preview, LinearLayout.LayoutParams(MATCH, main.dp(Frame.PREVIEW)).apply {
            marginStart = -main.dp(Frame.SIDE)
            marginEnd = -main.dp(Frame.SIDE)
        })
        if (kind == ICON_PDF) {
            page = PdfPreviews.load(main, item.path, main.listWidth(), main.dp(Frame.PREVIEW)) {
                preview.page = it
            }
        }
        if ((kind == ICON_IMAGE || kind == ICON_VIDEO) && textOf(item.path) != null) {
            val wide = main.listWidth()
            picture = Thumbnails.load(path, kind == ICON_VIDEO, wide, main.dp(Frame.PREVIEW)) {
                preview.picture = it
            }
        }
    }

    private fun addName(column: LinearLayout, name: String) {
        // It may break after _ or -, and is never cut in the middle.
        column.put(main.sheetText(name.replace(Regex("[_-]"), "$0\u200B"), NAME_SIZE, NAME_LINE, face = Style.BOLD)
            .apply {
                contentDescription = name
                isAccessibilityHeading = true
                if (!large) {
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                }
            }, 12)
        title?.let { column.put(label(it), Space.TIGHT) }
    }

    /** The facts that are read after the sheet is up. */
    private class Facts(val bytes: TextView, val modified: TextView, val extra: TextView?)

    private fun addFacts(
        column: LinearLayout, item: Detailed, name: String, kind: Int,
    ): Facts {
        val facts = ArrayList<Pair<Int, TextView>>()
        fun fact(@androidx.annotation.StringRes title: Int, value: String): TextView {
            val text = main.sheetText(value, Style.BODY, Style.BODY_LINE, face = Style.BOLD).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            facts.add(title to text)
            return text
        }
        val waiting = "\u2026"
        val bytes = fact(R.string.detail_size,
            if (!item.folder && item.size >= 0) size(item.size) else waiting)
        fact(R.string.detail_type, typeName(name, kind))
        val modified = fact(R.string.detail_modified, waiting)
        item.binned?.deletedAt?.let { fact(R.string.detail_deleted, Dates().dayAndTime(it)) }
        val extra = when {
            item.folder -> fact(R.string.detail_items, waiting)
            kind == ICON_IMAGE -> fact(R.string.detail_dimensions, waiting)
            kind == ICON_VIDEO || kind == ICON_AUDIO -> fact(R.string.detail_length, waiting)
            else -> null
        }
        val perRow = if (large) 1 else 2
        facts.chunked(perRow).forEach { cells ->
            val row = LinearLayout(main)
            for ((title, value) in cells) {
                row.addView(LinearLayout(main).apply {
                    orientation = LinearLayout.VERTICAL
                    isFocusable = true
                    put(label(main.getString(title)))
                    put(value)
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
            if (cells.size < perRow) row.addView(View(main), LinearLayout.LayoutParams(0, 0, 1f))
            column.put(row, 8)
        }
        return Facts(bytes, modified, extra)
    }

    /** Where it is, and the ways there. */
    private fun addPlace(column: LinearLayout, item: Detailed) {
        column.put(label(main.getString(R.string.location)), 12)
        val place = item.place
        val folder = if (place == null) main.getString(R.string.no_record) else place(parentPath(place))
        fun line(value: String) = main.sheetText(value, Style.SECONDARY, 20f, face = Style.BOLD)
        val binned = item.binned
        if (binned != null) {
            column.put(line(main.getString(R.string.recycle_bin)))
            column.put(label(main.getString(R.string.deleted_from)), 12)
        }
        column.put(line(folder).apply { gapUnder(Frame.TEXT_TO_BUTTONS) })
        if (binned != null) {
            column.put(PartsRow(main).apply {
                tag = STICKY
                fun add(@androidx.annotation.StringRes title: Int, run: () -> Unit) =
                    addView(PartView(main, main.getString(title), Fill.QUIET, null, Style.MARK) { run() })
                add(R.string.restore) {
                    close()
                    binned.restore()
                }
                if (place != null && item.open) add(R.string.open_original_folder) {
                    close()
                    openFolder(parentPath(place))
                }
            })
        } else if (place != null) {
            val show = showFile?.takeIf { !inFolder && !item.folder }
            val open = if (inFolder) R.string.open
                else if (show != null) R.string.show_in_folder else R.string.open_folder
            column.put(PartsRow(main).apply {
                tag = STICKY
                fun add(@androidx.annotation.StringRes title: Int, run: () -> Unit) =
                    addView(PartView(main, main.getString(title), Fill.QUIET, null, Style.MARK) { run() })
                if (item.open) add(open) {
                    close()
                    when {
                        show != null -> show(place)
                        !inFolder -> openFolder(parentPath(place))
                        item.folder -> openFolder(item.path)
                        else -> files.open(item.path)
                    }
                }
                add(R.string.copy_path) { copy(String(place, Charsets.UTF_8)) }
                moreLike?.let { like -> add(R.string.more_like_this) { like(item.path) } }
            })
        }
    }

    private fun readFacts(item: Detailed, path: String, kind: Int, facts: Facts) {
        val bytes = facts.bytes
        val modified = facts.modified
        val extra = facts.extra
        read {
            val values = LongArray(2) { -1 }
            if (isArchiveCopy(main, item.path) || isIncomingCopy(main, item.path)) {
                // The app's own file, which the engine of a test build does not stat.
                val copy = File(path)
                values[0] = copy.length()
                values[1] = copy.lastModified() / 1000
            } else {
                NativeCore.statEntries(root, packList(listOf(item.path)), 0, 1, values)
            }
            show {
                if (!item.folder && values[0] >= 0) bytes.text = size(values[0])
                if (!item.folder && values[0] < 0) bytes.text = main.getString(R.string.unknown)
                modified.text = if (values[1] >= 0) Dates().dayAndTime(values[1])
                    else main.getString(R.string.unknown)
            }
            if (item.folder) {
                var total = 0L
                var shownAt = Perf.now()
                val direct = walkFiles(item.path, closed::get) { _, length ->
                    total += length
                    if (Perf.now() - shownAt > EVERY * 1_000_000) {
                        shownAt = Perf.now()
                        val sofar = total
                        show { bytes.text = size(sofar) + "\u2026" }
                    }
                }
                val sum = total
                show {
                    bytes.text = if (direct < 0) main.getString(R.string.unknown) else size(sum)
                    extra?.text = if (direct < 0) main.getString(R.string.unknown)
                        else String.format(java.util.Locale.getDefault(), "%,d", direct)
                }
            } else if (extra != null) {
                val value = media(path, kind)
                    ?: (if (kind == ICON_IMAGE) bounds(path) else null)
                    ?: main.getString(R.string.unknown)
                show { extra.text = value }
            }
        }
    }

    /** A picture's dimensions, or how long a recording is, as the system has them on record. */
    /** A picture's size as its own header has it, for one the media store hasn't measured. */
    private fun bounds(path: String): String? {
        val found = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, found)
        return if (found.outWidth <= 0 || found.outHeight <= 0) null
        else main.getString(R.string.dimensions, found.outWidth, found.outHeight)
    }

    private fun media(path: String, kind: Int): String? = try {
        main.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.DURATION),
            "${MediaStore.MediaColumns.DATA}=?", arrayOf(path), null)?.use {
            if (!it.moveToFirst()) null
            else if (kind == ICON_IMAGE) {
                if (it.getInt(0) <= 0 || it.getInt(1) <= 0) null
                else main.getString(R.string.dimensions, it.getInt(0), it.getInt(1))
            } else {
                it.getLong(2).takeIf { ms -> ms > 0 }
                    ?.let { ms -> DateUtils.formatElapsedTime((ms + 500) / 1000) }
            }
        }
    } catch (e: Exception) {
        null
    }

    /** What kind of thing it is in words, with its extension after. */
    private fun typeName(name: String, kind: Int): String {
        val word = main.resources.getStringArray(R.array.detail_types)[kind]
        val extension = markText(name).takeIf { kind != ICON_FOLDER } ?: return word
        return "$word ($extension)"
    }

    private fun place(folder: ByteArray): String {
        val path = String(folder, Charsets.UTF_8)
        val volume = Volumes.of(folder)
        val top = volume?.root ?: root
        if (!isWithin(folder, top)) return path
        val under = path.removePrefix(String(top, Charsets.UTF_8)).split('/').filter { it.isNotEmpty() }
        val name = volume?.label ?: main.getString(R.string.internal_storage)
        return (listOf(name) + under).joinToString(" \u203a ")
    }

    private fun copy(path: String) {
        main.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(main.getString(R.string.copy_path), path))
        // From Android 13 the system says so itself.
        if (Build.VERSION.SDK_INT < 33) {
            close()
            say(main.getString(R.string.path_copied))
        }
    }

    // Several

    private fun several(column: LinearLayout) {
        val folders = items.any { it.folder }
        column.put(label(main.resources.getQuantityString(
            if (folders) R.plurals.items_selected else R.plurals.files_selected,
            items.size, items.size)).apply { isAccessibilityHeading = true })
        val total = main.sheetText("\u2026", TOTAL_SIZE, TOTAL_LINE, face = Fonts.face(main, "0")).apply {
            maxLines = 1
        }
        column.put(total)
        val split = Split(main)
        column.put(split, 8, 12, main.dp(Frame.SPLIT))
        count(Shares(column, total, split, folders))
    }

    /** The total, the bar of its shares and the legend under it, as they are counted. */
    private inner class Shares(
        column: LinearLayout, private val total: TextView, private val split: Split,
        private val folders: Boolean,
    ) {
        private val legend = List(LINES) { Line() }
        private val rows = ArrayList<Pair<View, List<Line>>>()

        init {
            for (pair in legend.chunked(if (large) 1 else 2)) {
                val row = LinearLayout(main)
                pair.forEachIndexed { i, line ->
                    row.addView(line.view, LinearLayout.LayoutParams(0, WRAP, 1f)
                        .apply { if (i > 0) marginStart = main.dp(COLUMN_GAP) })
                }
                column.put(row, if (column.childCount > 3) Space.TIGHT else 0)
                rows.add(row to pair)
            }
            // The last line's baseline stands as far from the sheet's foot as a menu's.
            val text = legend[0].metrics
            column.setPadding(0, 0, 0, maxOf(0, main.dp(Frame.END - Frame.BOTTOM) -
                (main.dp(Frame.SPLIT) - text.bottom + text.top) / 2 - text.bottom))
        }

        fun fill(sum: Long, of: LongArray, many: IntArray, done: Boolean) {
            total.text = size(sum) + if (done) "" else "\u2026"
            val kinds = (1 until ICON_KINDS).filter { many[it] > 0 }.sortedByDescending { of[it] }
            val named = if (kinds.size <= LINES) kinds.size else LINES - 1
            val entries = kinds.take(named).map { Entry(it, of[it], many[it]) } +
                if (kinds.size > named) listOf(Entry(ICON_FILE, kinds.drop(named).sumOf { of[it] },
                    kinds.drop(named).sumOf { many[it] }, rest = true)) else emptyList()
            legend.forEachIndexed { i, line -> line.show(entries.getOrNull(i)) }
            // While folders are being counted an empty row keeps its room; then it takes none.
            rows.forEach { (row, lines) ->
                val empty = lines.all { it.view.visibility != View.VISIBLE }
                row.visibility = if (empty && (done || !folders)) View.GONE else View.VISIBLE
            }
            split.shares = entries.map { main.getColor(Tone.of(it.kind).fill) to it.bytes }
        }
    }

    /** Adds up what is known at once, then what has to be read. */
    private fun count(shares: Shares) {
        val bytes = LongArray(ICON_KINDS)
        val counts = IntArray(ICON_KINDS)
        fun add(name: ByteArray, length: Long) {
            val kind = iconFor(String(name, Charsets.UTF_8))
            bytes[kind] += length
            counts[kind]++
        }
        items.forEach { if (!it.folder && it.size >= 0) add(nameIn(it.place ?: it.path), it.size) }
        if (counts.any { it > 0 }) shares.fill(bytes.sum(), bytes, counts, false)

        read {
            bytes.fill(0)
            counts.fill(0)
            var shownAt = Perf.now()
            fun sofar(done: Boolean) {
                val sum = bytes.sum()
                val of = bytes.copyOf()
                val many = counts.copyOf()
                show { shares.fill(sum, of, many, done) }
            }
            val files = items.filter { !it.folder }
            val values = LongArray(files.size * 2) { -1 }
            if (files.isNotEmpty()) {
                NativeCore.statEntries(root, packList(files.map { it.path }), 0, files.size, values)
            }
            files.forEachIndexed { i, item ->
                add(nameIn(item.place ?: item.path), maxOf(0, values[i * 2]))
            }
            for (folder in items.filter { it.folder }) {
                walkFiles(folder.path, closed::get) { name, length ->
                    add(name, length)
                    if (Perf.now() - shownAt > EVERY * 1_000_000) {
                        shownAt = Perf.now()
                        sofar(false)
                    }
                }
            }
            sofar(true)
        }
    }

    private class Entry(val kind: Int, val bytes: Long, val count: Int, val rest: Boolean = false)

    private fun name(entry: Entry) = main.getString(if (entry.rest) R.string.the_rest else when (entry.kind) {
        ICON_AUDIO -> R.string.audio
        ICON_IMAGE -> R.string.images
        ICON_VIDEO -> R.string.videos
        ICON_DOCUMENT -> R.string.documents
        ICON_APK -> R.string.apps
        ICON_ARCHIVE -> R.string.zip
        ICON_PDF -> R.string.pdf
        ICON_SHEET -> R.string.sheets
        else -> R.string.other
    })

    /** One line of the legend: mark, kind, count and size. */
    private inner class Line {
        private val mark = View(main)
        private val kind = main.sheetText(" ", Style.DETAIL, Style.DETAIL_LINE).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val amount = main.sheetText(" ", Style.DETAIL, Style.DETAIL_LINE, face = Style.BOLD)
        val metrics: android.graphics.Paint.FontMetricsInt get() = amount.paint.fontMetricsInt
        val view = LinearLayout(main).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = main.dp(Frame.SPLIT)
            isFocusable = true
            visibility = View.INVISIBLE
            addView(mark, LinearLayout.LayoutParams(main.dp(SWATCH_WIDE), main.dp(SWATCH_HIGH))
                .apply { marginEnd = main.dp(Space.SMALL) })
            addView(kind, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(amount)
        }

        fun show(entry: Entry?) {
            view.visibility = if (entry == null) View.INVISIBLE else View.VISIBLE
            if (entry == null) return
            val cut = main.dp(SWATCH_CUT) / 2f
            mark.background = Slant(main.getColor(Tone.of(entry.kind).fill), cut, cut)
            kind.text = android.text.SpannableString("${name(entry)} ${entry.count}").apply {
                setSpan(android.text.style.ForegroundColorSpan(main.getColor(R.color.ink_soft)),
                    length - entry.count.toString().length, length, 0)
            }
            amount.text = size(entry.bytes)
        }
    }
}

/** The kinds side by side to scale, each wide enough to see. */
private class Split(context: Context) : View(context) {
    /** Colour and bytes of each. */
    var shares: List<Pair<Int, Long>> = emptyList()
        set(value) {
            field = value
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        if (shares.isEmpty()) return
        val gap = context.dp(Space.TIGHT).toFloat()
        val room = width - gap * (shares.size - 1)
        // As the drawing: none less than about a fifteenth of the whole.
        val least = shares.sumOf { it.second } / 21
        val weights = shares.map { maxOf(it.second, least, 1L).toFloat() }
        val all = weights.sum()
        val cut = context.dp(SPLIT_CUT).toFloat()
        var x = 0f
        shares.forEachIndexed { i, (colour, _) ->
            val wide = room * weights[i] / all
            paint.color = colour
            shape.rewind()
            shape.moveTo(x + if (i == 0) 0f else cut, 0f)
            shape.lineTo(x + wide, 0f)
            shape.lineTo(x + wide - if (i == shares.lastIndex) 0f else cut, height.toFloat())
            shape.lineTo(x, height.toFloat())
            shape.close()
            canvas.drawPath(shape, paint)
            x += wide + gap
        }
    }
}

/** The top of one item's details: its picture, or a block of its kind's colour. */
@SuppressLint("ViewConstructor")
private class Preview(context: Context, private val kind: Int, private val mark: String) : View(context) {
    private val tone = Tone.of(kind)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (kind == ICON_FOLDER) R.color.well else tone.fill)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (kind == ICON_FOLDER) R.color.ink else tone.on)
        textSize = context.spPx(56f)
        typeface = Fonts.face(context, mark)
    }
    private val shape = Path()
    private val whole = Rect()

    /** A PDF's first page, shown whole. */
    var page: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    private val edge = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1).toFloat()
        color = context.getColor(R.color.pdf_edge)
    }
    private val sheet = RectF()

    var picture: Thumbnails.Thumb? = null
        set(value) {
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val first = page
        if (first != null) {
            val scale = minOf(w / first.width, h / first.height)
            val left = (w - first.width * scale) / 2
            val top = (h - first.height * scale) / 2
            sheet.set(left, top, w - left, h - top)
            canvas.drawBitmap(first, null, sheet, null)
            canvas.drawRect(sheet, edge)
            return
        }
        val image = picture?.bitmap
        if (image != null) {
            whole.set(0, 0, width, height)
            // The middle of it, filling the space.
            val scale = maxOf(w / image.width, h / image.height)
            val wide = (w / scale).toInt()
            val high = (h / scale).toInt()
            val left = (image.width - wide) / 2
            val top = (image.height - high) / 2
            canvas.drawBitmap(image, Rect(left, top, left + wide, top + high), whole, null)
            if (picture?.video == true) PlayMark.draw(canvas, 0f, 0f, width, height)
            return
        }
        shape.slanted(0f, 0f, w, h, 0f, context.dp(Frame.PREVIEW_CUT).toFloat())
        canvas.drawPath(shape, fill)
        if (kind == ICON_FOLDER) {
            val wide = context.dp(PREVIEW_FOLDER_WIDE).toFloat()
            val high = context.dp(PREVIEW_FOLDER_HIGH).toFloat()
            // At the side, as the letters are.
            drawFolder(canvas, shape, ink, context.dp(Frame.SIDE).toFloat(), (h - high) / 2, wide, high)
            return
        }
        canvas.drawText(mark, context.dp(Frame.SIDE).toFloat(), h / 2 - (ink.ascent() + ink.descent()) / 2, ink)
    }
}
