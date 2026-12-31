package app.blitzfiles.preview

import android.app.Activity
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.NativeCore
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.ListPane
import app.blitzfiles.browse.parts
import app.blitzfiles.core.ICON_KINDS
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Work
import app.blitzfiles.core.iconFor
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.similar.Titles

/** Folders' files are added up by kind this many at a time. */
private const val COUNT_CHUNK = 512
/** The rows laid out ahead of a scroll, and those kept behind it before more are. */
private const val ROWS_AHEAD = 48
internal const val ROWS_BEHIND = 8
/** More of them than [ROWS_AHEAD], to reach past the screen. */
private const val ROWS_EXTRA = 24

/**
 * What the list reads off the main thread for what is on screen: sizes and dates, a folder's
 * shares by kind, and the rows about to scroll into view.
 */
class RowLoading(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val pane: ListPane,
) {
    /** Given each batch of sizes and dates as it arrives: [written] entries from [first]. */
    var onRead: (listing: Listing, first: Int, values: LongArray, written: Int) -> Unit =
        { _, _, _, _ -> }

    /** Told which rows are on screen once a list has settled. */
    var onSettled: (listing: Listing, first: Int, last: Int) -> Unit = { _, _, _ -> }

    private var preparedAt = 0

    /** The latest folder asked to be added up. */
    @Volatile
    private var adding = 0

    /** A new list is going on screen. */
    fun restart() {
        preparedAt = 0
    }

    /**
     * Fills the strip under the title with [listing]'s shares, adding them up once the folder is
     * on screen, behind everything else.
     */
    fun addUp(listing: Listing, dir: ByteArray) {
        val id = ++adding
        // Nothing of the strip is worked out or filled in until the list is on screen.
        views.list.onNextFrameCommitted {
            if (id != adding || activity.isDestroyed) return@onNextFrameCommitted
            listing.parts?.let { return@onNextFrameCommitted views.showParts(dir, it) }
            Work.count.execute {
                val bytes = kindBytes(listing, dir) { id != adding } ?: return@execute
                Work.main.post {
                    if (activity.isDestroyed) return@post
                    val made = parts(activity, bytes)
                    listing.parts = made
                    // The path may not be up yet for a listing that has since been replaced.
                    if (pane.adapter.listing === listing) views.showParts(dir, made)
                }
            }
        }
    }

    /** Bytes of [listing]'s files by kind. Folders' contents aren't counted. Blocking. */
    private fun kindBytes(listing: Listing, dir: ByteArray, cancelled: () -> Boolean): LongArray? {
        val list = listing.list
        val bytes = LongArray(ICON_KINDS)
        val known = listing.hasAllStats
        val values = LongArray(COUNT_CHUNK * 2)
        var from = 0
        while (from < list.count) {
            if (cancelled()) return null
            var written = minOf(COUNT_CHUNK, list.count - from)
            if (!known) written = NativeCore.statEntries(dir, list.bytes, from, written, values)
            if (written <= 0) break
            for (i in 0 until written) {
                val at = from + i
                if (list.type(at) == PackedList.DIRECTORY) continue
                val size = if (known) listing.size(at) else values[i * 2]
                if (size <= 0) continue
                val name = String(list.bytes, list.start(at), list.end(at) - list.start(at))
                bytes[iconFor(name)] += size
            }
            from += written
        }
        return bytes
    }

    /** Lays out the rows about to scroll into view, off the main thread. */
    fun prepareAhead(dy: Int) {
        // A dragged thumb jumps: what is ahead now is no guide to what comes next.
        if (pane.adapter.dragging) return
        val listing = pane.adapter.listing
        val first = views.layout.findFirstVisibleItemPosition()
        if (first < 0 || kotlin.math.abs(first - preparedAt) < ROWS_BEHIND) return
        preparedAt = first
        val forwards = dy >= 0
        val from = first - if (forwards) ROWS_BEHIND else ROWS_AHEAD
        val width = pane.adapter.rowWidth()
        Work.text.removeCallbacksAndMessages(null)
        Work.text.post { pane.aheadRows.prepare(listing, from, from + ROWS_AHEAD + ROWS_EXTRA, width) }
    }

    /**
     * After storage may have changed: reads the rows on screen again, redrawing them only if
     * they differ, and forgets the others' so that they are read when next seen.
     */
    fun refresh() {
        if (activity.isDestroyed || !pane.made) return
        val listing = pane.adapter.listing
        // What a sort or an archive read is compared as a whole.
        if (listing.archive != null || listing.hasAllStats) return
        val dir = listing.dir ?: if (listing.isResults) root else return
        val first = views.layout.findFirstVisibleItemPosition()
        val last = minOf(views.layout.findLastVisibleItemPosition(), listing.list.count - 1)
        if (first < 0 || last < first) return
        listing.forgetOutside(first, last)
        val count = last - first + 1
        Work.stat.execute {
            val values = LongArray(count * 2)
            val written = NativeCore.statEntries(dir, listing.list.bytes, first, count, values)
            if (written <= 0) return@execute
            Work.main.post {
                if (pane.adapter.listing !== listing || activity.isDestroyed) return@post
                val differs = (0 until written).any {
                    listing.size(first + it) != values[it * 2] ||
                        listing.modified(first + it) != values[it * 2 + 1]
                }
                if (!differs) return@post
                listing.setStats(first, values, written)
                onRead(listing, first, values, written)
                pane.adapter.detailsChanged(first, written)
            }
        }
    }

    /** Titles for rows whose details wait for nothing from storage, with a screen ahead. */
    private fun loadTitles(listing: Listing, from: Int, last: Int) {
        val to = last + (last - from)
        if (!Titles.wanted(listing, from, to)) return
        val app = activity.applicationContext
        Work.stat.execute {
            if (!Titles.load(app, root, listing, from, to)) return@execute
            Work.main.post { retitled(listing, from, to) }
        }
    }

    private fun retitled(listing: Listing, from: Int, to: Int) {
        if (pane.adapter.listing !== listing || activity.isDestroyed) return
        pane.adapter.detailsChanged(from, minOf(to, listing.list.count - 1) - from + 1)
    }

    /** Stats the visible folder rows that haven't been, in one batch, and asks for titles. */
    fun loadDetails() {
        if (activity.isDestroyed || !pane.made || pane.adapter.dragging ||
            views.list.scrollState != RecyclerView.SCROLL_STATE_IDLE) return
        val listing = pane.adapter.listing
        val layout = views.layout
        var from = layout.findFirstVisibleItemPosition()
        var last = minOf(layout.findLastVisibleItemPosition(), listing.list.count - 1)
        if (from < 0) return
        // Search results are full paths, which the folder they are read from doesn't change.
        val dir = listing.dir ?: if (listing.isResults) root
            else return loadTitles(listing, from, last)
        onSettled(listing, from, last)
        val top = from
        val bottom = last
        while (from <= last && listing.size(from) != Listing.NOT_LOADED) from++
        while (last >= from && listing.size(last) != Listing.NOT_LOADED) last--
        if (from > last) return loadTitles(listing, top, bottom)
        val first = from
        val count = last - from + 1
        val titled = Titles.wanted(listing, top, bottom)
        val app = activity.applicationContext
        Work.stat.execute {
            val values = LongArray(count * 2)
            val written = NativeCore.statEntries(dir, listing.list.bytes, first, count, values)
            // With the sizes, so that a row's line changes once.
            val changed = titled && Titles.load(app, root, listing, top, bottom)
            if (written <= 0 && !changed) return@execute
            Work.main.post {
                if (written > 0) {
                    listing.setStats(first, values, written)
                    onRead(listing, first, values, written)
                    if (pane.adapter.listing === listing && !activity.isDestroyed) {
                        pane.adapter.detailsChanged(first, written)
                    }
                }
                if (changed) retitled(listing, top, bottom)
            }
        }
    }
}
