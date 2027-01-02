package app.blitzfiles.browse

import android.content.Context
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.iconFor
import app.blitzfiles.design.listWidth
import app.blitzfiles.home.loadMediaIds
import app.blitzfiles.ops.SelectionActions
import app.blitzfiles.preview.ScrollStats
import app.blitzfiles.preview.Thumbnails

/** How long after a scroll settles its pictures are counted, ms. */
private const val REPORT_AFTER_MS = 1000L

class FileListAdapter(
    private val context: Context,
    private val list: RecyclerView,
    private val rows: RowFactory,
    private val onOpen: (listing: Listing, i: Int) -> Unit,
    private val selection: SelectionActions,
    /** A finger went down on a folder. [onPressAbort] follows if it wasn't a tap. */
    private val onPress: (path: ByteArray) -> Unit,
    private val onPressAbort: () -> Unit,
) : RecyclerView.Adapter<FileListAdapter.Holder>() {

    var listing = Listing(null, PackedList(ByteArray(8)))
        private set

    /** Off until the first frame has been drawn. */
    var thumbnails = false

    /** The fast scroll thumb is held: rows fly past, so nothing ahead of them is asked for. */
    var dragging = false

    private val typeNames = context.resources.getStringArray(R.array.type_names)

    private var thumbnailPassPosted = false
    private val thumbnailPass = Runnable {
        thumbnailPassPosted = false
        loadThumbnails()
    }
    private var forwards = true
    private val report = Runnable { ScrollStats.log() }
    private val arrived: (Thumbnails.Thumb) -> Unit = { takeThumbnails() }

    fun rowWidth(): Int =
        if (list.width > 0) list.width else context.listWidth()

    val rowHeight get() = rows.metrics.height

    /** The width of one row or grid cell. */
    private fun itemWidth(grid: Boolean): Int =
        rowWidth().let { if (grid) context.gridCell(it) else it }

    /**
     * From one set of search results to the next, only the ends of the list are added or removed,
     * and the rows that stay are bound again. A row redraws only if it looks different. There is
     * no diff: with about a dozen rows visible, comparing those costs less than finding moves
     * among 200 results that are mostly re-ranked.
     */
    fun show(next: Listing) {
        val old = listing
        listing = next
        if (!old.isResults || !next.isResults) {
            notifyDataSetChanged()
            return
        }
        val before = old.list.count
        val after = next.list.count
        if (after < before) notifyItemRangeRemoved(after, before - after)
        if (after > before) notifyItemRangeInserted(before, after - before)
        val both = minOf(before, after)
        if (both > 0) notifyItemRangeChanged(0, both, CONTENT)
    }

    /** Redraws only the detail lines of [count] rows from [from]. */
    fun detailsChanged(from: Int, count: Int) = notifyItemRangeChanged(from, count, CONTENT)

    /** Redraws which rows are marked, or whether rows can be. */
    fun selectionChanged() = notifyItemRangeChanged(0, itemCount, CONTENT)

    /**
     * Asks for the pictures of the rows on screen, then of about two screens ahead, nearest
     * first, in place of what was asked for before.
     */
    fun loadThumbnails() {
        if (!thumbnails) return
        takeThumbnails()
        val layout = list.layoutManager as LinearLayoutManager
        val first = layout.findFirstVisibleItemPosition()
        val last = layout.findLastVisibleItemPosition()
        val wants = ArrayList<Thumbnails.Want>()
        if (first >= 0) {
            if (Thumbnails.ids == null) loadMediaIds(context)
            val ahead = if (dragging) 0 else (last - first + 1) * 2
            for (i in first..last) want(i, true, wants)
            for (i in 1..ahead) want(if (forwards) last + i else first - i, false, wants)
        }
        Thumbnails.show(this, wants,
            dragging || list.scrollState != RecyclerView.SCROLL_STATE_IDLE)
    }

    private fun want(i: Int, visible: Boolean, into: ArrayList<Thumbnails.Want>) {
        if (i < 0 || i >= listing.list.count) return
        val made = listing.row(i)
        val path = (if (made != null) made.thumbPath else thumbPath(listing, i)) ?: return
        val side = if (listing.grid) rows.metrics.cellSide(itemWidth(true)) else rows.metrics.cell
        if (Thumbnails.cached(path, listing.modified(i), side)?.soft == false) return
        val video = iconFor(path.substringAfterLast('/')) == ICON_VIDEO
        into.add(Thumbnails.want(path, video, side, side, arrived).also { it.visible = visible })
    }

    /** Rows take what has arrived; only those that got one are drawn again. */
    private fun takeThumbnails() {
        for (i in 0 until list.childCount) (list.getChildAt(i) as FileRow).takeThumbnail()
    }

    private fun askSoon() {
        if (!thumbnails || thumbnailPassPosted) return
        thumbnailPassPosted = true
        list.post(thumbnailPass)
    }

    /** The rows on screen when last scrolled, as one number. */
    private var range = 0L

    fun scrolled(dy: Int) {
        if (dy != 0) forwards = dy > 0
        // Most frames of a scroll show the same rows as the one before.
        val layout = list.layoutManager as LinearLayoutManager
        val now = layout.findFirstVisibleItemPosition().toLong().shl(32) +
            layout.findLastVisibleItemPosition()
        if (now == range) return
        range = now
        askSoon()
    }

    /** Logs how the pictures kept up, a moment after the list has settled. */
    fun scrollStateChanged(state: Int) {
        list.removeCallbacks(report)
        if (state == RecyclerView.SCROLL_STATE_IDLE) list.postDelayed(report, REPORT_AFTER_MS)
    }

    override fun onViewAttachedToWindow(holder: Holder) = holder.row.takeThumbnail()

    /** A row waiting to be used again keeps no picture alive. */
    override fun onViewRecycled(holder: Holder) = holder.row.dropThumbnail()

    override fun getItemCount() = listing.list.count

    override fun getItemViewType(position: Int) = if (listing.grid) CELL else ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val start = Perf.now()
        val row = FileRow(context, rows.metrics, typeNames, rows.art, viewType == CELL)
        row.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            if (row.grid) ViewGroup.LayoutParams.WRAP_CONTENT else rows.metrics.height)
        val holder = Holder(row)

        // A tap or long press acts on what was under the finger when it went down, however the
        // list has changed by the time it is recognised.
        var pressed: Listing? = null
        var pressedAt = 0
        fun target(action: (Listing, Int) -> Unit): Boolean {
            val on = (if (row.fromTouch) pressed else row.listing) ?: return false
            action(on, if (row.fromTouch) pressedAt else row.position)
            return true
        }
        row.setOnClickListener {
            target { on, i ->
                if (selection.tapped(on, i)) return@target
                // The folder replaces this row: a press fading on it would only draw frames
                // ahead of the one with the folder in it.
                if (on.list.type(i) == PackedList.DIRECTORY) row.jumpDrawablesToCurrentState()
                onOpen(on, i)
            }
        }
        // Consumed even if nothing is selected, so that lifting the finger is not also a tap.
        row.setOnLongClickListener {
            target { on, i -> selection.longPressed(on, i, row) }
        }
        row.onDown = {
            val on = row.listing
            pressed = on
            pressedAt = row.position
            if (on != null && !selection.selecting &&
                on.list.type(pressedAt) == PackedList.DIRECTORY) {
                onPress(on.path(pressedAt))
            }
        }
        row.onAbort = onPressAbort
        row.onStale = {
            val i = holder.bindingAdapterPosition
            if (i != RecyclerView.NO_POSITION) bind(row, i)
        }
        Perf.frame.bindNs += Perf.now() - start
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val start = Perf.now()
        bind(holder.row, position)
        Perf.frame.bindNs += Perf.now() - start
        askSoon()
    }

    private fun bind(row: FileRow, position: Int) {
        // Usually made ahead of time, off the main thread. If not, it is made here.
        val text = rows.row(listing, position, itemWidth(row.grid),
            listing.row(position) ?: row.text, row.grid)
        listing.store(text)
        row.listing = listing
        row.position = position
        row.show(text)
        row.mark(selection.isSelected(listing, position), selection.selecting, selection.picking,
            picked(position - 1), picked(position + 1))
    }

    private fun picked(i: Int) =
        i >= 0 && i < listing.list.count && selection.isSelected(listing, i)

    class Holder(val row: FileRow) : RecyclerView.ViewHolder(row)

    companion object {
        const val ROW = 0
        const val CELL = 1
        private val CONTENT = Any()
    }
}

/** Counts the time spent laying rows out, apart from binding them. */
private inline fun timingLayout(layout: () -> Unit) {
    val start = Perf.now()
    val bound = Perf.frame.bindNs
    layout()
    Perf.frame.layoutNs += Perf.now() - start - (Perf.frame.bindNs - bound)
}

class TimedGridLayoutManager(private val context: Context, width: Int) :
    GridLayoutManager(context, context.gridColumns(width)) {
    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        if (width > 0) spanCount = context.gridColumns(width)
        timingLayout { super.onLayoutChildren(recycler, state) }
    }
}

class TimedLayoutManager(context: Context) : LinearLayoutManager(context) {
    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) =
        timingLayout { super.onLayoutChildren(recycler, state) }
}
