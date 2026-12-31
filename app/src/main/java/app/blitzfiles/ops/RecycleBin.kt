package app.blitzfiles.ops

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.text.LineBreaker
import android.os.Bundle
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.Empties
import app.blitzfiles.browse.EmptyState
import app.blitzfiles.browse.ScreenHeader
import app.blitzfiles.core.Dates
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.parentPath
import app.blitzfiles.core.walkFiles
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.listWidth
import app.blitzfiles.design.pressShape
import app.blitzfiles.design.slantFill
import app.blitzfiles.design.slanted
import app.blitzfiles.design.spPx
import app.blitzfiles.design.title
import app.blitzfiles.design.twoLines
import app.blitzfiles.similar.Part
import app.blitzfiles.similar.Titles
import app.blitzfiles.similar.titleLine

/** The lean of a picked row's end, dp. */

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val LEFTOVERS_SHOWN = 5
/** In text sizes, as a list's rows have it: the least a cut title is given. */
private const val LEAST_TITLE = 8
/** As the header of a folder has it. */
private const val NO_SIZE = -1L

/** The recycle bin: what is in it, where each item was and when it was deleted. */
class BinScreen(
    private val activity: Activity,
    private val root: ByteArray,
    private val selected: LinkedHashSet<String>,
    private val onSelectionChanged: () -> Unit,
    private val onRestore: (List<TrashItem>) -> Unit,
    private val onDelete: (List<TrashItem>) -> Unit,
    private val onEmpty: (List<TrashItem>) -> Unit,
    private val onLeftovers: (List<ByteArray>) -> Unit,
) {
    var items = emptyList<TrashItem>()
        private set
    private var leftovers = emptyList<ByteArray>()
    private var loads = 0
    /** Documents' titles, by the item's id. */
    private var titles = emptyMap<String, String>()
    private val detailPaint by lazy {
        android.text.TextPaint().apply {
            textSize = activity.spPx(Style.DETAIL)
            typeface = Style.MEDIUM
        }
    }
    private val dates = Dates()
    private val adapter = Adapter()

    private val header = ScreenHeader(activity).apply {
        title.id = View.NO_ID
        title.title(activity.getString(R.string.recycle_bin))
    }
    private val selectAll = header.tool(R.drawable.ic_select_all, R.string.select_all) {
        items.forEach { selected.add(keyOf(it.id)) }
        changed()
    }
    private val empty = header.tool(R.drawable.ic_delete, R.string.empty_bin) { onEmpty(items) }.apply {
        setImageDrawable(activity.icon(R.drawable.ic_delete, R.color.danger))
    }
    init {
        header.clearTool {
            selected.clear()
            changed()
        }
    }
    /** Sizes of the files that have been selected, by id. */
    private val sizes = HashMap<String, Long>()
    private val art = TypeArt(activity)
    private val message = TextView(activity).apply {
        textSize = Style.BODY
        setTextColor(activity.getColor(R.color.ink_soft))
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(activity.dp(Space.EDGE), activity.dp(Space.EDGE), activity.dp(Space.EDGE),
            activity.dp(Space.EDGE))
        breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private fun leftoverLine(face: android.graphics.Typeface) = TextView(activity).apply {
        textSize = Style.BODY
        typeface = face
        setTextColor(activity.getColor(R.color.ink))
        setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), activity.dp(Space.TIGHT))
    }
    private val leftoverTitle = leftoverLine(Style.BOLD).apply { isAccessibilityHeading = true }
    private val leftoverText = leftoverLine(Style.REGULAR)
    private val leftoverRow = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        // Clear of the first row, which has a fill of its own once selected.
        setPadding(0, activity.dp(Space.SMALL), 0, activity.dp(Space.EDGE))
        addView(leftoverTitle)
        addView(leftoverText)
        addView(activity.textButton(activity.getString(R.string.leftovers_move), Look.TONAL) {
            onLeftovers(leftovers)
        }.apply {
            slantFill(R.color.tonal, Style.FIELD_CUT)
            setPadding(activity.dp(Space.EDGE * 2), 0, activity.dp(Space.EDGE * 2), 0)
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            marginStart = activity.dp(Space.EDGE)
            topMargin = activity.dp(Space.SMALL)
        })
    }

    private val rows = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        itemAnimator = null
        adapter = this@BinScreen.adapter
    }
    private val pictures: BinPictures = BinPictures(rows, { items }) {
        for (i in 0 until rows.childCount) (rows.getChildAt(i) as Row).takePicture()
    }

    val view = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(activity.getColor(R.color.background))
        // Keeps touches off what is underneath.
        isClickable = true
        addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(leftoverRow, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(message, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(rows, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    fun chosen() = items.filter { keyOf(it.id) in selected }

    /** The bin is about to be shown again. */
    fun opening() = showNothing(false)

    /** Reads the bin again. The old rows stay until the new ones are known. */
    fun load() {
        val load = ++loads
        // Read again while known to be empty, it stays as it is.
        if (items.isEmpty() && nothing?.visibility != View.VISIBLE) show(R.string.loading)
        Work.stat.execute {
            val listed = Operations.files.listTrash()
            // With the list, so that no row changes after it shows.
            val found = titlesOf((listed as? Listed.Ok)?.items.orEmpty())
            Work.main.post {
                if (load != loads) return@post
                titles = found
                items = when (listed) {
                    is Listed.Ok -> listed.items.sortedByDescending { it.deletedAt ?: 0 }
                    is Listed.Failed -> emptyList()
                }
                selected.retainAll(items.mapTo(HashSet()) { keyOf(it.id) })
                show(when {
                    listed is Listed.Failed -> R.string.bin_failed
                    else -> 0
                })
                changed()
            }
        }
        // Looks through all of storage, so it holds up nothing else.
        Work.sort.execute {
            val left = Operations.files.listLeftovers()
            Work.main.post {
                if (load != loads) return@post
                showLeftovers((left as? Listed.Ok)?.items ?: emptyList())
            }
        }
    }

    /** Looked up by where each was. Blocking. */
    private fun titlesOf(listed: List<TrashItem>): Map<String, String> {
        val known = listed.filter { it.kind != TrashKind.FOLDER && !it.incomplete &&
            it.originalPath != null }
        val found = Titles.find(activity.applicationContext, root,
            known.map { it.originalPath!! }, known.map { it.storedAt })
        return known.indices.mapNotNull { i ->
            found[i]?.let { keyOf(known[i].id) to it.text }
        }.toMap()
    }

    private fun showLeftovers(found: List<ByteArray>) {
        // One being written by a running copy is not left over.
        leftovers = if (Operations.running == null) found else emptyList()
        leftoverRow.visibility = if (leftovers.isEmpty()) View.GONE else View.VISIBLE
        if (leftovers.isEmpty()) return
        val shown = leftovers.toList()
        describeLeftovers(shown, null)
        val load = loads
        // Their sizes are added up behind everything else; they can be large.
        Work.count.execute {
            val values = LongArray(2)
            val bytes = shown.map { path ->
                var sum = 0L
                val inside = walkFiles(path, { load != loads }) { _, length -> sum += length }
                if (inside < 0) {
                    values.fill(NO_SIZE)
                    NativeCore.statEntries(root, packList(listOf(path)), 0, 1, values)
                    sum = values[0]
                }
                sum
            }
            Work.main.post { if (load == loads) describeLeftovers(shown, bytes) }
        }
    }

    private fun folderOf(path: ByteArray): String {
        val folder = parentPath(path)
        return if (folder.contentEquals(root)) activity.getString(R.string.internal_storage)
        else Volumes.at(folder)?.label ?: String(nameIn(folder), Charsets.UTF_8)
    }

    private fun describeLeftovers(found: List<ByteArray>, bytes: List<Long>?) {
        val count = found.size
        fun size(value: Long) = if (value < 0) activity.getString(R.string.unknown)
            else Formatter.formatShortFileSize(activity, value)
        val lines = ArrayList<String>()
        if (count == 1) {
            leftoverTitle.text = activity.getString(R.string.leftover_in, folderOf(found[0]))
            if (bytes != null) lines.add(size(bytes[0]))
        } else {
            leftoverTitle.text =
                activity.resources.getQuantityString(R.plurals.leftover_copies, count, count)
            found.take(LEFTOVERS_SHOWN).forEachIndexed { i, path ->
                lines.add(activity.getString(R.string.leftover_line, folderOf(path),
                    bytes?.let { size(it[i]) } ?: "\u2026"))
            }
            val more = count - LEFTOVERS_SHOWN
            if (more > 0) {
                lines.add(activity.resources.getQuantityString(R.plurals.and_more, more, more))
            }
        }
        lines.add(activity.resources.getQuantityString(R.plurals.original_kept, count))
        leftoverText.text = lines.joinToString("\n")
    }

    private fun show(text: Int) {
        message.visibility = if (text == 0) View.GONE else View.VISIBLE
        if (text != 0) message.setText(text)
        showNothing(text == 0 && items.isEmpty())
        val any = if (items.isEmpty()) View.GONE else View.VISIBLE
        selectAll.visibility = any
        empty.visibility = any
        showSelection()
    }

    /** Made when the bin is first found empty; it takes the rows' place. */
    private var nothing: EmptyState? = null

    private fun showNothing(shown: Boolean) {
        val made = nothing ?: if (!shown) return else EmptyState(activity).also {
            it.show(Empties.bin)
            view.addView(it, view.indexOfChild(rows), LinearLayout.LayoutParams(MATCH, 0, 1f))
            nothing = it
        }
        made.visibility = if (shown) View.VISIBLE else View.GONE
        rows.visibility = if (shown) View.GONE else View.VISIBLE
    }

    /** The header says what is selected, as a folder's does, or else what is in the bin. */
    private fun showSelection() {
        val chosen = chosen()
        val selecting = chosen.isNotEmpty()
        empty.visibility = if (selecting || items.isEmpty()) View.GONE else View.VISIBLE
        header.selected(chosen.size, R.string.recycle_bin)
        if (!selecting) {
            header.line.text = if (items.isEmpty()) "" else
                activity.resources.getQuantityString(R.plurals.items, items.size, items.size)
            return
        }
        val files = chosen.filter { it.kind != TrashKind.FOLDER }
        val unsized = files.filter { keyOf(it.id) !in sizes }
        if (unsized.isNotEmpty()) {
            header.line.text = activity.getString(R.string.sizing)
            Work.stat.execute {
                val values = LongArray(unsized.size * 2) { NO_SIZE }
                NativeCore.statEntries(root, packList(unsized.map { it.storedAt }), 0,
                    unsized.size, values)
                Work.main.post {
                    unsized.forEachIndexed { i, item ->
                        sizes[keyOf(item.id)] = maxOf(0L, values[i * 2])
                    }
                    showSelection()
                }
            }
            return
        }
        val size = Formatter.formatShortFileSize(activity, files.sumOf { sizes[keyOf(it.id)] ?: 0 })
        val folders = chosen.size - files.size
        header.line.text = if (folders == 0) size else {
            val named = activity.resources.getQuantityString(R.plurals.folder_count, folders, folders)
            if (files.isEmpty()) named else activity.getString(R.string.folders_files_size, named,
                activity.resources.getQuantityString(R.plurals.files, files.size, files.size), size)
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    fun changed() {
        adapter.notifyDataSetChanged()
        showSelection()
        onSelectionChanged()
    }

    private fun nameOf(item: TrashItem) = String(item.name(), Charsets.UTF_8)

    private fun describe(item: TrashItem): CharSequence {
        val from = item.originalPath?.let {
            val folder = parentPath(it)
            if (folder.contentEquals(root)) activity.getString(R.string.internal_storage)
            else String(folder, Charsets.UTF_8).let { text ->
                Volumes.shortFolder(text) ?: text.removePrefix(String(root, Charsets.UTF_8) + "/")
            }
        }
        var detail = if (from == null) activity.getString(R.string.no_record) else {
            val day = item.deletedAt?.let { dates.day(it) } ?: ""
            activity.getString(R.string.bin_detail, from, day)
        }
        if (item.incomplete) detail = activity.getString(R.string.partly_deleted_detail, detail)
        val title = titles[keyOf(item.id)]
        if (title != null && from != null) detail = titled(title, from, item.deletedAt)
        val name = nameOf(item)
        return twoLines(name, detail, activity.getColor(
            if (keyOf(item.id) in selected) R.color.on_selected else R.color.ink_soft))
    }

    /** A row's second line with a title: the folder makes way for it first, then the day. */
    private fun titled(title: String, from: String, deletedAt: Long?): String {
        val parts = listOfNotNull(Part(activity.getString(R.string.bin_from, from), 0),
            deletedAt?.let { Part(activity.getString(R.string.bin_deleted, dates.day(it)), 1) })
        // Beside the edges, the picture and its gap.
        val width = activity.listWidth() -
            activity.dp(Space.EDGE * 2 + Space.PICTURE + Space.PICTURE_GAP)
        return titleLine(title, parts, width.toFloat(), detailPaint.textSize * LEAST_TITLE,
            detailPaint::measureText, { text, room ->
                TextUtils.ellipsize(text, detailPaint, room, TextUtils.TruncateAt.END).toString()
            })
    }

    // The touch listener only notes the item; the click is the view's own.
    @SuppressLint("ClickableViewAccessibility")
    private inner class Row(context: Context) : TextView(context) {
        var item: TrashItem? = null
        private var pressed: TrashItem? = null
        private var picked = false
        private val mark = SelectionMark(context)
        private val picture = RowPicture()

        private val shape = Slant(context.getColor(R.color.selected), 0f, context.dp(Frame.PICKED_CUT).toFloat(),
            context.dp(Style.SELECTED_INSET))

        init {
            textSize = Style.BODY
            typeface = Style.MEDIUM
            setTextColor(context.getColor(R.color.ink))
            minHeight = context.dp(Space.ROW)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = context.dp(Space.PICTURE_GAP)
            // A picked row is slanted, as its fill is.
            foreground = context.pressShape { w, h ->
                val inset = if (picked) context.dp(Style.SELECTED_INSET).toFloat() else 0f
                slanted(0f, inset, w, h - inset, 0f, if (picked) context.dp(Frame.PICKED_CUT).toFloat() else 0f)
            }
            background = shape
            // After the background, whose own padding would replace it.
            setPadding(context.dp(Space.EDGE), context.dp(Space.SMALL),
                context.dp(Space.EDGE), context.dp(Space.SMALL))
            // Set once: what arrives later is only drawn, and lays nothing out again.
            picture.setBounds(0, 0, pictures.side, pictures.side)
            setCompoundDrawablesRelative(picture, null, null, null)
            layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) pressed = item
                false
            }
            setOnClickListener {
                val on = pressed ?: item
                pressed = null
                val key = keyOf(on?.id ?: return@setOnClickListener)
                if (!selected.remove(key)) selected.add(key)
                changed()
            }
        }

        fun show(next: TrashItem) {
            if (item?.storedAt?.contentEquals(next.storedAt) != true) picture.picture = null
            item = next
            picked = keyOf(next.id) in selected
            text = describe(next)
            // In full for TalkBack, which the line may not be.
            contentDescription = titles[keyOf(next.id)]?.let { "${nameOf(next)}, $it, $text" }
            setTextColor(context.getColor(if (picked) R.color.on_selected else R.color.ink))
            shape.alpha = if (picked) 255 else 0
            // Under the mark, the empty space keeps the words where they are.
            picture.hidden = picked
            picture.icon = art.of(
                if (next.kind == TrashKind.FOLDER) ICON_FOLDER else iconFor(nameOf(next)),
                nameOf(next), false)
            takePicture()
            invalidate()
        }

        /** Takes this row's picture if it is in memory. */
        fun takePicture() {
            val made = item?.let(pictures::cached) ?: return
            if (made === picture.picture) return
            picture.picture = made
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!picked) return
            val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - paddingStart - context.dp(Space.PICTURE)
                else paddingStart
            mark.draw(canvas, this, left.toFloat(), (height - mark.blockHeight) / 2, 1f)
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isCheckable = true
            @Suppress("DEPRECATION")
            info.isChecked = picked
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.action_restore, context.getString(R.string.restore)))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.action_delete_forever, context.getString(R.string.delete_forever)))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            val on = item ?: return false
            when (action) {
                R.id.action_restore -> onRestore(listOf(on))
                R.id.action_delete_forever -> onDelete(listOf(on))
                else -> return super.performAccessibilityAction(action, arguments)
            }
            return true
        }
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(Row(parent.context)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as Row).show(items[position])
            pictures.soon()
        }

        override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) =
            (holder.itemView as Row).takePicture()
    }
}
