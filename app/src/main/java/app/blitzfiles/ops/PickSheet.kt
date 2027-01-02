package app.blitzfiles.ops

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.archive.readArchive
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.DOT
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.parentPath
import app.blitzfiles.core.textOf
import app.blitzfiles.core.walkFiles
import app.blitzfiles.design.Fill
import app.blitzfiles.design.Frame
import app.blitzfiles.design.PartView
import app.blitzfiles.design.PartsRow
import app.blitzfiles.design.Space
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.dp
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.sheetText
import app.blitzfiles.design.style
import app.blitzfiles.design.title
import app.blitzfiles.preview.FilePicture

/** Sizes are read this many at a time, and shown no more often than this. */
private const val STATS = 500
private const val TELL_MS = 100L
/** What the window keeps for all of the sheet but its list, and the fewest rows shown, dp. */
private const val AROUND_LIST = 280
private const val LEAST_ROWS = 2

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val SLASH = '/'.code.toByte()

/** Where in the archive [path] is, empty for its top. */
private fun innerParent(path: ByteArray) = path.copyOf(maxOf(0, path.lastIndexOf(SLASH)))

/** The name of the item at [at]. */
private fun Pick.nameAt(at: Int) =
    String(if (inner.isEmpty()) names[at] else nameIn(inner[at]), Charsets.UTF_8)

/** What is being placed: "Moving 3 items", or with one, its name. */
fun Context.pickWords(pick: Pick): String {
    val count = pick.count
    if (count > 1) {
        return resources.getQuantityString(if (pick.saving != null) R.plurals.saving_items
            else when (pick.kind) {
                OpKind.MOVE -> R.plurals.moving_items
                OpKind.EXTRACT ->
                    if (pick.inner.isEmpty()) R.plurals.zip_files else R.plurals.extracting_items
                OpKind.RESTORE -> R.plurals.restoring_items
                else -> R.plurals.copying_items
            }, count, count)
    }
    return getString(if (pick.saving != null) R.string.saving_item else when (pick.kind) {
        OpKind.MOVE -> R.string.moving_item
        OpKind.RESTORE -> R.string.restoring_item
        OpKind.EXTRACT -> R.string.extracting_item
        else -> R.string.copying_item
    }, pick.nameAt(0))
}

/** The line in the dock that says what is being placed, and opens the list of it. */
@SuppressLint("ViewConstructor")
class PickSummary(context: Context, open: () -> Unit) : LinearLayout(context) {
    private val words = TextView(context).apply {
        style(TextStyle.NAME_SMALL)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    private val show = TextView(context).apply {
        style(TextStyle.BUTTON)
        setText(R.string.pick_show)
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(Space.TOUCH)
        setPadding(context.dp(Space.MID), context.dp(Space.TIGHT), context.dp(Space.MID),
            context.dp(Space.TIGHT))
        background = ColorDrawable(context.getColor(R.color.tonal))
        foreground = context.pressTint()
        isFocusable = true
        isScreenReaderFocusable = true
        setOnClickListener { open() }
        addView(words, LayoutParams(0, WRAP, 1f).apply { marginEnd = context.dp(Space.MID) })
        addView(show)
    }

    fun say(text: String) {
        if (words.text.toString() != text) words.text = text
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/** A list no higher than the window has room for, that scrolls before its sheet is dragged. */
@SuppressLint("ViewConstructor")
private class SheetList(context: Context) : RecyclerView(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val most = maxOf(context.dp(Space.ROW * LEAST_ROWS),
            resources.displayMetrics.heightPixels - context.dp(AROUND_LIST))
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Pulling down shows what is above; only at the top does it drag the sheet away.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && canScrollVertically(-1)) {
            parent.requestDisallowInterceptTouchEvent(true)
        }
        return super.dispatchTouchEvent(event)
    }
}

private class Row(
    view: View, val picture: FilePicture, val name: TextView, val detail: TextView,
    val remove: ImageButton,
) : RecyclerView.ViewHolder(view)

/**
 * The sheet that lists what is being copied, moved, extracted, restored or saved, each with a
 * button that leaves it out. Closing it changes nothing else. Main thread.
 */
class PickSheet(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    /** An item was left out. */
    private val changed: () -> Unit,
    /** The last one was. */
    private val emptied: () -> Unit,
) {
    fun open() {
        val first = Session.pick ?: return
        Shown(first).open()
    }

    /** One showing of the sheet. [first] is the pick as it was when it opened. */
    private inner class Shown(private val first: Pick) : RecyclerView.Adapter<Row>() {
        private val sizes = PickSizes(first.count)
        private val art = TypeArt(activity)
        private val title = activity.sheetText("", TextStyle.SHEET_TITLE).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
            isAccessibilityHeading = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val total = activity.sheetText("", TextStyle.DETAIL)
        private val list = SheetList(activity)

        @Volatile
        private var closed = false

        fun open() {
            list.layoutManager = LinearLayoutManager(activity)
            list.adapter = this
            val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            content.addView(title)
            content.addView(total)
            content.addView(list, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = activity.dp(Frame.AFTER_HEAD)
                bottomMargin = activity.dp(Frame.TEXT_ABOVE)
            })
            content.addView(PartsRow(activity).apply {
                addView(PartView(activity, activity.getString(R.string.close), Fill.QUIET, null,
                    TextStyle.SHEET_BUTTON) { views.sheets.dismiss() })
            }, LinearLayout.LayoutParams(MATCH, WRAP))
            head()
            views.sheets.custom(title.text.toString(), content) {
                closed = true
                list.adapter = null
            }
            read()
        }

        private fun head() {
            val pick = Session.pick ?: return
            val words = activity.pickWords(pick)
            if (title.text.toString() != words) title.title(words)
            val bytes = sizes.total()
            total.text = listOfNotNull(
                activity.resources.getQuantityString(R.plurals.items, sizes.size, sizes.size),
                if (bytes < 0) null else size(bytes),
            ).joinToString(DOT)
        }

        private fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)

        /** Reads the sizes on a thread of its own: files first, then what the folders hold. */
        private fun read() {
            first.saving?.let { saving ->
                saving.sizes.forEachIndexed { i, size -> sizes.set(i, size) }
                head()
                return
            }
            Thread({
                val found = ArrayList<Pair<Int, Long>>()
                var told = System.nanoTime()
                fun tell() {
                    if (found.isEmpty()) return
                    val batch = ArrayList(found)
                    found.clear()
                    told = System.nanoTime()
                    Work.main.post {
                        if (closed) return@post
                        batch.forEach { sizes.set(it.first, it.second) }
                        notifyItemRangeChanged(0, sizes.size, Unit)
                        head()
                    }
                }
                if (first.inner.isNotEmpty()) readInner(found) else readStored(found) {
                    if (System.nanoTime() - told >= TELL_MS * 1_000_000) tell()
                }
                tell()
            }, "blitz-pick").start()
        }

        /** What an archive says of the files chosen in it. Its folders have no size there. */
        private fun readInner(found: MutableList<Pair<Int, Long>>) {
            // All that is chosen at one time is in one folder, but nothing here depends on it.
            val folders = HashMap<String, Map<String, Long>>()
            first.inner.forEachIndexed { i, path ->
                if (closed) return
                if (first.innerFolders.getOrElse(i) { false }) return@forEachIndexed
                val parent = innerParent(path)
                val within = folders.getOrPut(String(parent, Charsets.ISO_8859_1)) {
                    readArchive(first.sources[0], parent).children
                        .associate { String(it.name, Charsets.ISO_8859_1) to it.size }
                }
                within[String(nameIn(path), Charsets.ISO_8859_1)]?.let { found.add(i to it) }
            }
        }

        private fun readStored(found: MutableList<Pair<Int, Long>>, tell: () -> Unit) {
            val paths = if (first.kind == OpKind.RESTORE) first.held else first.sources
            var from = 0
            while (from < paths.size && !closed) {
                val some = paths.subList(from, minOf(paths.size, from + STATS))
                val values = LongArray(some.size * 2) { -1 }
                NativeCore.statEntries(root, packList(some), 0, some.size, values)
                some.indices.forEach {
                    if (!first.folders[from + it] && values[it * 2] >= 0) {
                        found.add(from + it to values[it * 2])
                    }
                }
                from += some.size
                tell()
            }
            for (i in paths.indices) {
                if (closed) return
                if (!first.folders[i]) continue
                var sum = 0L
                walkFiles(paths[i], { closed }) { _, length -> sum += length }
                if (closed) return
                found.add(i to sum)
                tell()
            }
        }

        /** The folder [dir] from the top of storage, or on a card or drive, under its name. */
        private fun folderName(dir: ByteArray): String {
            val whole = String(dir, Charsets.UTF_8)
            Volumes.shortFolder(whole)?.let { return it }
            val top = String(root, Charsets.UTF_8)
            return when {
                whole == top -> activity.getString(R.string.internal_storage)
                whole.startsWith("$top/") -> whole.substring(top.length + 1)
                else -> whole
            }
        }

        /** Where the item that was at [i] comes from. */
        private fun origin(i: Int): String {
            if (first.saving != null) return activity.getString(R.string.pick_from_app)
            if (first.inner.isNotEmpty()) {
                val parent = String(innerParent(first.inner[i]), Charsets.UTF_8)
                val zip = String(first.names[0], Charsets.UTF_8)
                return if (parent.isEmpty()) zip else "$zip/$parent"
            }
            if (first.kind == OpKind.RESTORE) {
                return first.places[i]?.let { folderName(parentPath(it)) }
                    ?: activity.getString(R.string.pick_place_unknown)
            }
            return folderName(parentPath(first.sources[i]))
        }

        /** The file to take a thumbnail from, if the item is one on storage. */
        private fun stored(i: Int): String? = when {
            first.saving != null || first.inner.isNotEmpty() -> null
            first.kind == OpKind.RESTORE -> textOf(first.held[i])
            else -> textOf(first.sources[i])
        }

        override fun getItemCount() = sizes.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val line = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = activity.dp(Space.ROW)
                setPadding(0, activity.dp(Space.TIGHT), 0, activity.dp(Space.TIGHT))
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            }
            val side = activity.dp(Space.PICTURE)
            val picture = FilePicture(activity, art, side)
            line.addView(picture, LinearLayout.LayoutParams(side, side).apply {
                marginEnd = activity.dp(Space.PICTURE_GAP)
            })
            fun text(style: TextStyle, cut: TextUtils.TruncateAt) =
                activity.sheetText("", style).apply {
                    maxLines = 1
                    ellipsize = cut
                }
            val name = text(TextStyle.ENTRY, TextUtils.TruncateAt.MIDDLE)
            val detail = text(TextStyle.DETAIL, TextUtils.TruncateAt.MIDDLE)
            val words = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isScreenReaderFocusable = true
                addView(name)
                addView(detail)
            }
            line.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
            lateinit var row: Row
            val remove = activity.iconButton(R.drawable.ic_close, R.string.cancel) {
                remove(row.bindingAdapterPosition)
            }
            line.addView(remove, activity.dp(Space.TOUCH), activity.dp(Space.TOUCH))
            row = Row(line, picture, name, detail, remove)
            return row
        }

        override fun onBindViewHolder(row: Row, position: Int) {
            val i = sizes.item(position)
            val name = if (first.inner.isEmpty()) String(first.names[i], Charsets.UTF_8)
                else String(nameIn(first.inner[i]), Charsets.UTF_8)
            val folder = if (first.inner.isEmpty()) first.folders[i]
                else first.innerFolders.getOrElse(i) { false }
            row.picture.show(name, stored(i), folder)
            row.name.text = name
            row.remove.contentDescription = activity.getString(R.string.pick_leave_out, name)
            detail(row, i, folder)
        }

        // Only a size has arrived: the picture stays as it is.
        override fun onBindViewHolder(row: Row, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) return onBindViewHolder(row, position)
            val i = sizes.item(position)
            detail(row, i, if (first.inner.isEmpty()) first.folders[i]
                else first.innerFolders.getOrElse(i) { false })
        }

        private fun detail(row: Row, i: Int, folder: Boolean) {
            val bytes = sizes.of(i)
            row.detail.text = listOfNotNull(
                activity.getString(R.string.pick_folder).takeIf { folder },
                if (bytes < 0) null else size(bytes),
                origin(i),
            ).joinToString(DOT)
        }

        override fun onViewRecycled(row: Row) = row.picture.clear()

        private fun remove(at: Int) {
            val pick = Session.pick
            // A row on its way out has no position.
            if (closed || pick == null || at == RecyclerView.NO_POSITION) return
            if (sizes.size == 1) {
                views.sheets.dismiss()
                return emptied()
            }
            sizes.removeAt(at)
            // What another app shares is held by what asked for the folder.
            val saving = pick.saving
            if (saving != null) saving.remove(at) else Session.pick = pick.without(at)
            notifyItemRemoved(at)
            head()
            changed()
        }
    }
}
