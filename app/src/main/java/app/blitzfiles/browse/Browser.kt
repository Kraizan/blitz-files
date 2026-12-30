package app.blitzfiles.browse

import app.blitzfiles.core.Volumes
import android.app.Activity
import android.os.CancellationSignal
import android.os.Parcelable
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.archive.archiveError
import app.blitzfiles.core.Bin
import app.blitzfiles.core.FrameInterval
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Work
import app.blitzfiles.core.indexFile
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import app.blitzfiles.design.FrameWatch
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.design.onNextFrameTimed
import app.blitzfiles.home.Category
import app.blitzfiles.home.HomeScreen
import app.blitzfiles.home.HomeStore
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Session
import app.blitzfiles.preview.ROWS_BEHIND
import app.blitzfiles.search.Search

/** A file this near the top of a list is in sight when it opens. */
private const val IN_SIGHT = 5

/** The place above the storage root. */
internal val HOME = ByteArray(0)

/** A folder's scroll position: what restores it, and the row to lay out from. */
private class Scroll(val state: Parcelable, val first: Int)

/** What a tap that opens a folder is measured by. */
private class Opening(val tapped: Long, val watch: FrameWatch?, val pace: FrameInterval?)

/** Which folder or category is shown, and moving between them. Main thread only. */
class Browser(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val pane: ListPane,
    private val lister: Lister,
    /** Where the latest lister.navigation is heading. */
    var target: ByteArray,
) {
    lateinit var actions: Actions
    lateinit var search: Search
    lateinit var topBar: TopBar
    lateinit var home: HomeScreen
    lateinit var startup: Startup
    lateinit var back: BackNavigation

    /** The folder or category behind the list. Null at home, and until the first one has loaded. */
    var folder: Listing? = null
        private set

    /** Where to return if a tapped folder turns out to be gone. Null after anything but a tap. */
    private var fallback: Listing? = null

    /** Cancels the category query of the latest lister.navigation. */
    private var querying: CancellationSignal? = null

    /** Scroll positions by folder, keyed byte for byte. */
    private val scrolls = HashMap<String, Scroll>()

    /** Counts the frames of the latest tap on a folder. */
    private var watch: FrameWatch? = null

    /** Lists where the app starts, which is a folder or category and not home. */
    fun start() {
        // Its result is handled on this thread, so after the views are in place.
        val signal = CancellationSignal().also { querying = it }
        lister.list(target, ++lister.navigation, 0, signal) { showFirst(it.listing) }
    }

    /** Stops whatever is still being read. */
    fun stop() {
        lister.navigation++
        querying?.cancel()
        lister.dropPrefetch()
    }

    /** Shows home, unless search results are showing. */
    fun showHome() {
        folder = null
        if (search.wantsResults) return
        pane.fast?.hide()
        home.appear()
    }

    fun openFolder(dir: ByteArray) {
        actions.bin.leave()
        actions.selection.clearSelection()
        val tapped = Perf.now()
        val ready = lister.take(dir)
        // Results stay on screen until the folder is ready.
        if (search.searching) search.close(restoreFolder = false)
        navigate(dir, tapped, restore = false, ready = ready)
    }

    /**
     * Opens the list of recent files with [path] selected, both in one frame. Home stays until
     * the list is ready, and altogether if the file is no longer there.
     */
    fun selectRecent(path: ByteArray) {
        if (actions.selection.picking) return views.say(R.string.choose_folder)
        actions.bin.leave()
        val from = lister.navigation
        Work.stat.execute {
            val values = LongArray(2)
            val read = NativeCore.statEntries(root, packList(listOf(path)), 0, 1, values)
            val gone = read > 0 && values[0] < 0 && values[1] < 0
            Work.main.post {
                // Something else may have been opened meanwhile.
                if (activity.isDestroyed || !views.homeShown || lister.navigation != from) return@post
                if (gone) sayRecentGone(path)
                else navigate(Category.RECENT.place, tapped = null, restore = false, select = path)
            }
        }
    }

    private fun sayRecentGone(path: ByteArray) {
        actions.selection.sayGone(1)
        refreshAfter(setOf(keyOf(path)), emptySet())
    }

    /**
     * [tapped] is when the user tapped, or null without a tap. [restore] returns to the folder's
     * scroll position, for going up; otherwise it opens at the top.
     */
    fun navigate(
        dir: ByteArray, tapped: Long?, restore: Boolean, ready: Prefetch? = null,
        /** A file to have selected when the list first shows. */
        select: ByteArray? = null,
    ) {
        views.hideSheet()
        actions.naming.cancelNaming()
        actions.selection.clearSelection()
        saveScroll()
        if (dir.isNotEmpty()) HomeStore.cancel()
        target = dir
        watch?.stop()
        watch = if (tapped != null) FrameWatch(views.root) else null
        val opening = tapped?.let { Opening(it, watch, FrameInterval(activity)) }
        back.sync()
        querying?.cancel()
        val signal = ready?.signal ?: CancellationSignal()
        querying = signal
        if (dir.isEmpty()) {
            lister.navigation++
            val left = !views.homeShown
            showHome()
            if (left && restore && views.homeShown) views.slideContent(back = true)
            return
        }
        val from = if (restore) scrolls[key(dir)]?.first ?: 0 else 0
        lister.list(dir, ++lister.navigation, from, signal, ready) {
            arrive(it, dir, opening, restore, select)
        }
    }

    /** Shows what a lister.navigation to [dir] found. [opening] is set if a tap started it. */
    private fun arrive(
        found: Found, dir: ByteArray, opening: Opening?, restore: Boolean, select: ByteArray?,
    ) {
        val listing = found.listing
        // A missing folder returns a tap on a row or in the path list to where it was.
        val previous = if (opening != null) folder else null
        if (listing.list.error != 0) {
            // A search from home has results on screen and nothing behind them.
            if (opening != null && previous == null) showHome()
            cannotOpen(dir, previous, listing.list.error)
            return
        }
        val at = select?.let(listing::indexOf) ?: -1
        if (select != null && at < 0) {
            target = HOME
            topBar.update()
            back.sync()
            return sayRecentGone(select)
        }
        fallback = previous
        saveScroll()
        val received = Perf.now()
        Perf.frame.reset()
        if (!restore) scrolls.remove(key(dir))
        showFolder(listing)
        if (select != null) {
            actions.selection.longPressed(listing, at, null)
            Session.selection.fromHome = true
            // With a row over it, if it is too far down to be in sight from the top.
            if (at >= IN_SIGHT) views.layout.scrollToPositionWithOffset(at, activity.dp(Space.ROW))
        }
        // Into a folder, or back out of one; search results stay as they are.
        if (!search.wantsResults && select == null) views.slideContent(back = restore)
        // The main thread's own part of the first frame, before any layout.
        val showMs = Perf.ms(received)
        opening?.watch?.arrived()
        // The same end point as ever; the start of the drawing only splits the time to it.
        views.list.onNextFrameTimed { drawStart, committedAt ->
            if (opening != null) {
                val tapped = opening.tapped
                if (found.sortMs.isNotEmpty()) logSort(tapped, committedAt, found.sortMs, listing)
                val shown = !restore && pane.adapter.listing === listing
                if (shown && listing.category != null) {
                    Perf.log("category ms=${Perf.ms(tapped, committedAt)}" +
                        " native=${found.nativeMs} prepare=${found.prepareMs}" +
                        " entries=${listing.list.count}")
                } else if (shown) {
                    val line = ("folder ms=${Perf.ms(tapped, committedAt)} native=${found.nativeMs}" +
                        " source=${found.source.name.lowercase()} prepare=${found.prepareMs}" +
                        " draw=${Perf.ms(received, committedAt)}" +
                        " show=$showMs ${found.prepareParts}" +
                        " entries=${listing.list.count} ${Perf.frame.fields()}" +
                        " wait=${Perf.ms(received, drawStart)} render=${Perf.ms(drawStart, committedAt)}" +
                        " frames=${opening.watch?.frames} passes=${opening.watch?.passes}")
                    opening.pace?.then { Perf.log("$line $it") }
                }
                showOpenTime(dir, tapped, committedAt)
            }
            startup.drawn(committedAt, listing)
            if (found.partial) reload()
        }
    }

    /** Written after the rows are on screen, and redraws only its own line. */
    private fun showOpenTime(dir: ByteArray, tapped: Long, committedAt: Long) {
        val current = folder
        if (current != null && current.place.contentEquals(dir)) {
            current.openMs = ((committedAt - tapped + 500_000) / 1_000_000).toInt()
            topBar.updateLine()
        }
    }

    /**
     * A tap returns to [back], or stays at home. Otherwise, such as when going back, go up
     * instead: whatever was below a missing folder went with it.
     */
    private fun cannotOpen(dir: ByteArray, back: Listing?, error: Int = 0) {
        val message = if (Category.at(dir) != null) R.string.cannot_load_category
            else R.string.cannot_open_folder
        val zip = archiveError(error)?.let { activity.getString(it) }
        views.notes.say(zip?.replaceFirstChar { it.uppercase() } ?: activity.getString(message))
        val previous = back?.place
        if (previous != null) {
            folder = back
            target = previous
            topBar.update()
            if (pane.adapter.listing !== back) {
                showFolder(back)
                views.list.onNextFrameCommitted { pane.loading.loadDetails() }
            }
            return
        }
        folder = null
        if (views.homeShown) {
            target = HOME
            topBar.update()
            return
        }
        if (!search.searching) pane.display(Listing(null, PackedList(ByteArray(8))))
        navigate(parentOf(dir), tapped = null, restore = true)
    }

    private fun parentOf(dir: ByteArray): ByteArray {
        val top = Volumes.of(dir)?.root ?: root
        if (Category.at(dir) != null || dir.contentEquals(top)) return HOME
        val slash = dir.lastIndexOf('/'.code.toByte())
        return if (slash > top.size) dir.copyOf(slash) else top
    }

    private fun showFirst(listing: Listing) {
        if (listing.list.error != 0) {
            cannotOpen(listing.place ?: root, back = null)
        } else {
            showFolder(listing)
        }
        views.root.onNextFrameCommitted {
            if (views.homeShown) startup.homeDrawn(it) else startup.drawn(it, listing)
        }
    }

    /** Makes [listing] the current folder, and draws it unless search results are showing. */
    private fun showFolder(listing: Listing) {
        folder = listing
        topBar.update()
        if (search.wantsResults) return
        pane.display(listing)
        // Home was still up when the header was updated: they are here for the list's first frame.
        topBar.showRecentChips()
        val saved = scrolls[key(listing.place ?: root)]
        if (saved != null) views.layout.onRestoreInstanceState(saved.state)
        else views.layout.scrollToPositionWithOffset(0, 0)
        views.showEmpty(if (listing.list.count == 0) Empties.of(listing) else null)
        if (actions.selection.picking) actions.render()
    }

    /**
     * Compares what [shown] was made from with storage, and its stats too if they were kept from
     * an earlier visit. Runs on the checking thread.
     */
    fun check(shown: Listing, id: Int) {
        val dir = shown.dir ?: return
        if (id != lister.navigation || shown.archive != null) return
        val start = Perf.now()
        val found = Bin.listDir(root, dir, shown.flags)
        val changed = !found.bytes.contentEquals(shown.raw.bytes)
        Perf.log("folderVerify ms=${Perf.ms(start)} changed=$changed")
        if (!changed && !shown.keptStats) return
        val actual = Sorting.arrange(dir, found, shown.order, useKept = false) {
            id != lister.navigation
        }
        actual?.flags = shown.flags
        val differs = actual != null && (changed || !actual.sameAs(shown))
        if (!changed && !differs) return
        Work.main.post {
            if (activity.isDestroyed) return@post
            if (differs && id == lister.navigation) {
                if (actual!!.list.error != 0) cannotOpen(dir, fallback) else updateListing(actual)
            }
            // The index is out of date even if the user has since moved on.
            views.root.onNextFrameCommitted {
                pane.loading.loadDetails()
                if (changed) SearchIndex.outdated(activity.indexFile(), root)
            }
        }
    }

    /** Replaces the current folder's listing, leaving the rows on screen where they are. */
    private fun updateListing(next: Listing, forget: Set<String> = emptySet()) {
        val old = folder ?: return
        if (!next.hasAllStats) {
            next.carryStats(old)
            next.forget(forget)
        }
        next.grid = old.grid
        next.openMs = old.openMs
        folder = next
        topBar.updateLine()
        if (search.wantsResults) return
        val layout = views.layout
        // Before layout, the rows on screen are an earlier list's; keep the pending position.
        val first =
            if (views.list.hasPendingAdapterUpdates()) RecyclerView.NO_POSITION
            else layout.findFirstVisibleItemPosition()
        val offset = layout.findViewByPosition(first)
            ?.let { layout.getDecoratedTop(it) - views.list.paddingTop } ?: 0
        pane.display(next)
        if (first >= 0 && first < old.list.count) {
            var at = 0
            while (at < next.list.count && !next.list.sameEntry(at, old.list, first)) at++
            // If that row is gone, stay at the same place in the list.
            if (at == next.list.count) at = maxOf(0, minOf(first, next.list.count - 1))
            layout.scrollToPositionWithOffset(at, offset)
        }
        views.showEmpty(if (next.list.count == 0) Empties.of(next) else null)
        if (actions.selection.picking) actions.render()
    }

    fun saveScroll() {
        val shown = folder ?: return
        if (pane.adapter.listing !== shown) return
        val state = views.layout.onSaveInstanceState() ?: return
        val first = maxOf(0, views.layout.findFirstVisibleItemPosition())
        scrolls[key(shown.place ?: return)] = Scroll(state, first)
    }

    /** The saved position of the folder being headed for, to keep with the activity's state. */
    fun scrollState(): Parcelable? = scrolls[key(target)]?.state

    fun restoreScroll(state: Parcelable) {
        scrolls[key(target)] = Scroll(state, 0)
    }

    /** Positions saved in an old order mean nothing in a new one. */
    fun forgetScrolls() = scrolls.clear()

    private fun key(path: ByteArray) = String(path, Charsets.ISO_8859_1)

    private fun logSort(tapped: Long, committedAt: Long, nativeMs: String, listing: Listing) {
        Perf.log("sort ms=${Perf.ms(tapped, committedAt)} native=$nativeMs" +
            " entries=${listing.list.count}")
    }

    /** Puts the folder on screen in the order now chosen for it, from the top. */
    fun rearrange(chosen: Long) {
        val shown = folder ?: return
        val dir = shown.dir ?: return
        // A lister.navigation under way reads the new choice itself.
        if (!dir.contentEquals(target)) return
        val id = ++lister.navigation
        val width = pane.width()
        Work.sort.execute {
            if (id != lister.navigation) return@execute
            val start = Perf.now()
            val order = Prefs.order(activity, dir)
            val next = shown.archive?.listing(dir, order)
                ?: Sorting.arrange(dir, shown.raw, order, useKept = true) { id != lister.navigation }
                ?: return@execute
            val nativeMs = Perf.ms(start)
            next.flags = shown.flags
            next.grid = shown.grid
            pane.sortRows.prepare(next, 0, if (next.grid) FIRST_CELLS else FIRST_ROWS, width)
            Work.main.post {
                if (id != lister.navigation || activity.isDestroyed) return@post
                next.openMs = shown.openMs
                scrolls.remove(key(dir))
                showFolder(next)
                views.list.onNextFrameCommitted {
                    logSort(chosen, it, nativeMs, next)
                    pane.loading.loadDetails()
                    pane.adapter.loadThumbnails()
                }
                // Also takes up again any check that the new navigation number dropped.
                Work.check.execute { check(next, id) }
            }
        }
    }

    /** Switches the folder or category between list and grid, keeping the first entry on screen. */
    fun setGrid(grid: Boolean) {
        val shown = folder ?: return
        val place = shown.place ?: return
        if (!place.contentEquals(target) || shown.grid == grid || shown.archive != null) return
        Prefs.setGrid(activity, place, grid)
        val first = maxOf(0, views.layout.findFirstVisibleItemPosition())
        val width = pane.width()
        Work.text.removeCallbacksAndMessages(null)
        Work.text.post {
            pane.aheadRows.prepare(shown, first - ROWS_BEHIND, first + FIRST_CELLS, width, grid = grid)
            Work.main.post {
                // The storage check may have replaced the listing meanwhile.
                val now = folder ?: return@post
                if (activity.isDestroyed || !place.contentEquals(now.place)) return@post
                now.grid = grid
                scrolls.remove(key(place))
                if (search.wantsResults) return@post
                pane.display(now)
                topBar.updateTools()
                views.layout.scrollToPositionWithOffset(first, 0)
                views.list.onNextFrameCommitted { pane.loading.loadDetails() }
            }
        }
    }

    fun toggleGrid() {
        val shown = folder ?: return
        setGrid(!shown.grid)
    }

    /**
     * Lists the current folder or category again from storage or MediaStore, leaving the rows on
     * screen where they are. [forget] holds paths whose details have to be read again.
     */
    fun reload(forget: Set<String> = emptySet()) {
        val shown = folder ?: return
        val place = shown.place ?: return
        if (!place.contentEquals(target)) return
        val first = if (pane.adapter.listing === shown) views.layout.findFirstVisibleItemPosition() else 0
        lister.list(place, ++lister.navigation, first - ROWS_BEHIND, CancellationSignal(), disk = true) { found ->
            if (found.listing.list.error != 0) {
                cannotOpen(place, null)
            } else {
                updateListing(found.listing, forget)
                views.list.onNextFrameCommitted {
                    pane.loading.loadDetails()
                    pane.adapter.loadThumbnails()
                }
            }
        }
    }

    /** A part of the path was tapped. */
    fun openPathPart(dir: ByteArray, current: Boolean) {
        if (actions.selection.selecting) return
        actions.bin.leave()
        if (search.searching) search.close(restoreFolder = false)
        else if (current) return views.list.scrollToPosition(0)
        navigate(dir, Perf.now(), restore = true)
    }

    fun restoreFolderList() {
        val shown = folder
        if (shown == null) {
            showHome()
        } else if (pane.adapter.listing !== shown) {
            showFolder(shown)
            views.list.onNextFrameCommitted {
                pane.loading.loadDetails()
                pane.adapter.loadThumbnails()
            }
        } else {
            views.showList()
            views.showEmpty(if (shown.list.count == 0) Empties.of(shown) else null)
            topBar.update()
        }
    }

    fun beginPick() {
        lister.dropPrefetch()
        views.hideSheet()
        if (search.searching) search.close(restoreFolder = true)
        // The rows lose their long press.
        pane.redrawSelection()
    }

    fun pickEnded() {
        pane.redrawSelection()
        topBar.update()
    }

    /** Up one, without the measurements of a tap. */
    fun goBack() = navigate(parentOf(target), tapped = null, restore = true)

    fun goHome() {
        if (target.isNotEmpty()) navigate(HOME, tapped = null, restore = true)
    }

    /** The folder on screen, if it has loaded and something can be put in it. */
    fun destination(): ByteArray? {
        val shown = folder ?: return null
        val dir = shown.dir ?: return null
        val there = !search.searching && dir.contentEquals(target) && pane.adapter.listing === shown
        return dir.takeIf { there && shown.archive == null }
    }

    /** Takes paths that are gone off a category or search results, or lists the folder again. */
    fun dropFromList(keys: Set<String>) {
        if (keys.isEmpty()) return
        dropFromResults(keys)
        val shown = folder ?: return
        if (shown.dir != null) reload() else shown.without(keys)?.let { updateListing(it) }
    }

    /**
     * An operation of the app's own has finished. [removed] is what has left its place, and
     * [written] what has new contents. Other folders are read from storage when next opened.
     */
    fun refreshAfter(removed: Set<String>, written: Set<String>) {
        lister.dropPrefetch()
        HomeStore.invalidate()
        home.forget(removed)
        home.refresh()
        SearchIndex.changedByUs(activity.indexFile(), root)
        search.forgetStats()
        dropFromResults(removed)
        val shown = folder ?: return
        if (shown.dir != null) reload(written)
        else shown.without(removed)?.let { updateListing(it) }
    }

    /** Takes paths that are gone off the category or search results on screen. */
    private fun dropFromResults(keys: Set<String>) {
        if (!pane.made || !pane.adapter.listing.isResults) return
        pane.adapter.listing.without(keys)?.let {
            pane.display(it)
            views.list.onNextFrameCommitted { pane.loading.loadDetails() }
            if (it.list.count == 0) views.showEmpty(Empties.search)
        }
    }
}
