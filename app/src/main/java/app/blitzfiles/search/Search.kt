package app.blitzfiles.search

import android.app.Activity
import android.os.Bundle
import android.os.Parcelable
import android.os.Process
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.Empties
import app.blitzfiles.browse.FIRST_ROWS
import app.blitzfiles.browse.ListPane
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.Menus
import app.blitzfiles.browse.RowFactory
import app.blitzfiles.browse.TopBar
import app.blitzfiles.collections.Collections
import app.blitzfiles.collections.Suggestions
import app.blitzfiles.external.Modes
import app.blitzfiles.core.FrameInterval
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.indexFile
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.design.onNextFrameTimed
import app.blitzfiles.design.windowWidth
import app.blitzfiles.home.Category
import app.blitzfiles.home.HomeStore
import app.blitzfiles.home.collectionId
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Session
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal const val SEARCH_LIMIT = 200
/** As long as a keystroke holds up its own frame for results: half a frame at 60 Hz. */
private const val SEARCH_WAIT_MS = 8L
/** How long the rest of the first rows wait, to stay clear of the results' frame. */
private const val REST_AFTER_MS = 32L
private const val STATE_SEARCHING = "searching"
private const val STATE_FILTERS = "filters"

/** Before trying again to change results that are being touched or are still moving. */
private const val STILL_MS = 100L

/** The results as they were left, to come back to. */
class Snapshot(
    val text: String, val filters: SearchFilters, val results: Listing, val scroll: Parcelable?,
    val limit: Int, val total: Int,
)

/** What a search narrows or orders by, as the engine takes it. */
private class Narrowed(
    val types: Int, val paths: ByteArray, val bounds: LongArray, val order: Int,
    val hidden: Boolean,
)

/** One search as it was asked for. */
private class Request(
    val ticket: Int,
    val run: Run,
    /** The most results asked for. */
    val limit: Int,
    /** The first row on screen, where the rows are laid out from. */
    val first: Int,
    /** The keystroke's time, or null for a rerun. */
    val typed: Long?,
    val text: String,
    /** Whether any filter is on. */
    val filtered: Boolean,
    val state: SearchIndex.State,
    /** Null for a plain search. */
    val narrowed: Narrowed?,
    /** The results on screen, whose rows can be used again. */
    val previous: Listing?,
    val width: Int,
    /** The rows that will be on screen. */
    val onScreen: Int,
    /** With fewer exact matches than this, similar names are looked for. */
    val screenful: Int,
    /** Whether what is inside PDFs is looked through after the names. */
    val inside: Boolean,
    /** Where the keystroke waits for the results. */
    val early: ArrayBlockingQueue<Runnable>?,
    val posted: Long,
    val pace: FrameInterval?,
)

/** When the results of a [Request] were made, for its line in the log. */
private class Made(
    val results: Listing, val start: Long, val nativeMs: String, val prepareMs: String,
    val ready: Long,
    /** Made by the second look, after the exact results. */
    val second: Boolean = false,
    /** What is inside PDFs is still being looked through. */
    val pending: Boolean = false,
)

/** Searching: the field, the filters and the results. Main thread only, but for making them. */
class Search(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val pane: ListPane,
    private val lister: Lister,
    private val browser: Browser,
    private val actions: Actions,
) {
    lateinit var topBar: TopBar
    lateinit var menus: Menus

    private val insideSearch = InsideSearch(activity)
    private val lines = ResultLines(activity) { listing, position ->
        if (searching && pane.adapter.listing === listing) pane.adapter.detailsChanged(position, 1)
    }

    var searching = false
        private set

    var filters = SearchFilters.NONE
        private set
    val row by lazy(LazyThreadSafetyMode.NONE) {
        FilterRow(activity, ::openPanel) {
            filters = it
            showRow()
            search(null)
        }
    }
    private var panel: FilterPanel? = null
    private val pages = Pages()
    /** All there are for the current query, or -1 until counted. */
    var total = -1
        private set
    /** The field is being filled in without a search. */
    private var quiet = false
    /** Whether a search has had the engine read files since they were last forgotten. */
    private var stated = false
    private var sources = 0

    /** (size, mtime) of results already read, by path, while searching. */
    private val foundStats = ConcurrentHashMap<String, LongArray>()

    /** Results are being shown by the keystroke that waited for them. */
    private var waiting = false
    /** The last search whose results went on screen. */
    private var shown = 0
    /** The query and filters they are of, as [key] gives them. */
    private var shownFor = ""

    /** Search results are, or are about to be, what the list shows. */
    val wantsResults
        get() = searching && (views.searchField.text.isNotEmpty() || filters.active)

    /** Takes what is typed in the field; [typed] is told of each change to it. */
    fun watchField(typed: () -> Unit) {
        pane.loading.onSettled = lines::want
        views.searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                views.showClear(!s.isNullOrEmpty())
                typed()
                if (searching && !quiet) search(Perf.now())
            }
        })
        views.searchField.setOnFocusChangeListener { _, focused ->
            if (focused && !searching) open()
        }
        views.searchField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                views.hideKeyboard()
                used()
            }
            action == EditorInfo.IME_ACTION_SEARCH
        }
    }

    /**
     * The user has made use of the results: opened one, or asked for them. A search that is
     * repeated is offered to be saved. Not with filters, nor while picking for another app.
     */
    fun used() {
        if (!wantsResults || filters.active || Modes.active || Session.pick != null) return
        Suggestions.searched(activity, views.searchField.text.toString())
    }

    fun save(state: Bundle) {
        state.putBoolean(STATE_SEARCHING, searching)
        state.putString(STATE_FILTERS, filters.save())
        // Kept in memory only. See [used] for what is remembered of searches.
        Session.query = views.searchField.text.toString()
    }

    /** Opens search again as [save] left it, if it was open. */
    fun restore(state: Bundle) {
        if (!state.getBoolean(STATE_SEARCHING)) return
        open()
        filters = SearchFilters.restore(state.getString(STATE_FILTERS))
        showRow()
        views.searchField.setText(Session.query)
        views.searchField.setSelection(views.searchField.text.length)
        if (!actions.selection.selecting) views.searchField.requestFocus()
        // A new process hasn't the collection's files yet.
        if (filters.collection != null) withCollections({}) {
            showRow()
            rerun()
        }
    }

    /** Reads the collections off the main thread, and gives what [read] found to [then]. */
    private fun <T> withCollections(read: () -> T, then: (T) -> Unit) {
        val app = activity.applicationContext
        Work.collections.execute {
            Collections.load(app)
            val found = read()
            Work.main.post { if (!activity.isDestroyed) then(found) }
        }
    }

    /** Opens search as the saved search of [id] was kept. */
    fun openSaved(id: String) {
        withCollections({ Collections.read(activity) { it.get(id)?.search } }) { saved ->
            if (saved == null || searching) return@withCollections
            open()
            filters = SearchFilters.restore(saved.filters)
            showRow()
            views.searchField.setText(saved.query)
            views.searchField.setSelection(views.searchField.text.length)
            if (saved.query.isEmpty()) search(null)
        }
    }

    /** What is searched for and how, to keep as a collection; null if there is nothing to keep. */
    fun toKeep(): Pair<String, String>? =
        if (wantsResults) views.searchField.text.toString() to filters.save() else null

    fun open() {
        // Opened over a collection's list, it looks inside that collection.
        val within = browser.folder?.takeIf { it.category == Category.COLLECTION && !views.homeShown }
            ?.place?.let(::collectionId)
        if (within != null) filters = filters.copy(collection = within)
        lister.dropPrefetch()
        HomeStore.cancel()
        views.hideSheet()
        if (views.pageShown) menus.closeSettings()
        browser.saveScroll()
        searching = true
        SearchIndex.searching(true, activity.indexFile(), root)
        // Before the chips and the keyboard take their room.
        views.searchOverHome = { close(restoreFolder = true) }
        views.setSearching(true)
        topBar.update()
        showRow()
        if (!actions.selection.selecting) views.showChips(row)
        findSources()
        Origins.refresh(activity)
    }

    private fun showRow() {
        val named = { id: String ->
            Collections.brief(id)?.name ?: activity.getString(R.string.collection)
        }
        val chips = rowChips(filters, named) { root ->
            Volumes.list.firstOrNull { it.path == root }?.label ?: root.substringAfterLast('/')
        }
        row.show(chips, filters.count)
    }

    private fun clearFilters() {
        filters = SearchFilters.NONE
        showRow()
        search(null)
    }

    /** The results on screen, to come back to with [restore]; null without any. */
    fun snapshot(): Snapshot? {
        if (!searching || !wantsResults || !pane.made || !pane.adapter.listing.isResults) return null
        return Snapshot(views.searchField.text.toString(), filters, pane.adapter.listing,
            views.layout.onSaveInstanceState(), pages.limit, total)
    }

    /** Opens search again as it was left, then brings the results up to date in place. */
    fun restore(left: Snapshot) {
        open()
        filters = left.filters
        showRow()
        quiet = true
        views.searchField.setText(left.text)
        views.searchField.setSelection(views.searchField.text.length)
        quiet = false
        views.showClear(left.text.isNotEmpty())
        pages.limit = left.limit
        total = left.total
        shown = Work.searchTicket
        shownFor = key()
        pane.display(left.results)
        left.scroll?.let(views.layout::onRestoreInstanceState)
        topBar.update()
        views.list.onNextFrameCommitted {
            pane.loading.loadDetails()
            pane.adapter.thumbnails = true
            pane.adapter.loadThumbnails()
        }
        search(null, Run.QUIET)
    }

    private fun key() = views.searchField.text.toString() + '\u0000' + filters.save()

    /** Loads the next results, as the list nears the end of what it has. */
    fun loadMore() {
        val listing = pane.adapter.listing
        // Only under this query's own results, and one page at a time.
        if (!searching || !listing.isResults || !listing.more || shown != Work.searchTicket ||
            pages.loading(Work.searchTicket)) return
        pages.next(listing.list.count)
        search(null, Run.PAGE)
    }

    /**
     * Loads every result, then runs [then]. If there are too many for that, or no telling how
     * many, [then] runs on those loaded and false is returned.
     */
    fun loadAll(then: () -> Unit): Boolean {
        val listing = pane.adapter.listing
        if (!listing.more) {
            then()
            return true
        }
        if (total < 0 || total > SELECT_MOST) {
            then()
            return false
        }
        pages.all(then)
        search(null, Run.PAGE)
        return true
    }

    private fun openPanel() {
        if (panel != null) return
        views.hideKeyboard()
        panel = FilterPanel(activity, views, root, filters, sources, ::count) { chosen ->
            panel = null
            if (!searching || activity.isDestroyed) return@FilterPanel
            val changed = chosen != null && chosen != filters
            if (changed) {
                filters = chosen!!
                showRow()
                search(null)
            } else if (wantsResults) {
                // Counting stopped what was still being looked for.
                search(null, Run.QUIET)
            }
        }.also { it.open() }
    }

    private fun roots() =
        listOf(String(root, Charsets.UTF_8)) + Volumes.list.map { it.path }

    /** Finds which source folders exist, then completes the panel's choices. */
    fun findSources() {
        val roots = roots()
        Work.stat.execute {
            val found = existingSources(roots)
            Work.main.post {
                if (activity.isDestroyed) return@post
                sources = found
                showRow()
                if (searching) return@post
                // Laid out once now, so that opening search doesn't have to.
                row.measure(
                    View.MeasureSpec.makeMeasureSpec(
                        activity.windowWidth(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            }
        }
    }

    /** Stops whatever is still being read. */
    fun stop() {
        cancel()
    }

    fun close(restoreFolder: Boolean) {
        searching = false
        SearchIndex.searching(false, activity.indexFile(), root)
        filters = SearchFilters.NONE
        pages.forget()
        views.searchOverHome = null
        views.showChips(null)
        cancel()
        lines.close()
        forgetStats()
        views.hideKeyboard()
        views.searchField.text.clear()
        views.searchField.clearFocus()
        views.setSearching(false)
        topBar.update()
        views.showMessage(null)
        if (restoreFolder) browser.restoreFolderList()
    }

    /** What was read of files may no longer be so. */
    fun forgetStats() {
        foundStats.clear()
        // Only if the engine holds any: resuming mustn't be what loads it.
        if (!stated) return
        stated = false
        NativeSearch.forgetFiles()
    }

    /** Keeps what the rows of the results have read. */
    fun read(listing: Listing, first: Int, values: LongArray, written: Int) {
        if (!searching || !listing.isResults) return
        for (i in 0 until written) {
            foundStats[keyOf(listing.path(first + i))] =
                longArrayOf(values[i * 2], values[i * 2 + 1])
        }
    }

    private fun cancel() {
        NativeCore.indexCancel(Work.searchTicket)
    }

    fun rerun() {
        if (!searching) return
        // A card or drive that has gone takes its filter with it.
        val there = filters.volumes.filter { root -> Volumes.list.any { it.path == root } }
        if (there != filters.volumes) {
            filters = filters.copy(volumes = there)
            showRow()
        }
        // While the panel counts, it is what needs to know.
        panel?.recount() ?: search(null, Run.QUIET)
    }

    private fun narrowed(chosen: SearchFilters): Narrowed? {
        if (!chosen.active && chosen.order == ResultOrder.BEST) return null
        stated = true
        val bounds = chosen.bounds(LocalDate.now(), ZoneId.systemDefault(),
            WeekFields.of(Locale.getDefault()).firstDayOfWeek)
        val members = chosen.collection?.let { id ->
            Collections.read(activity) { list ->
                list.get(id)?.members?.filter { it.present }?.map { it.path }
            }
        }
        return Narrowed(chosen.types, chosen.paths(roots(), members.orEmpty()), bounds, chosen.order.ordinal,
            Prefs.hidden(activity))
    }

    /** Rows that fit a screen without the keyboard, header and field. */
    private fun screenful() =
        activity.resources.displayMetrics.heightPixels / pane.adapter.rowHeight - 2

    /** Runs the query in the field. [typed] is the keystroke time, or null otherwise. */
    private fun search(typed: Long?, asked: Run = Run.NEW) {
        // Not in place over results that are still another query's.
        val run = if (asked == Run.QUIET && shownFor != key()) Run.NEW else asked
        // Only the user's typing moves results that have something selected. More of them, under
        // the ones there, moves nothing.
        if (typed == null && run != Run.PAGE && actions.selection.holdSearch()) return
        cancel()
        val ticket = ++Work.searchTicket
        if (run == Run.NEW) {
            pages.reset()
            total = -1
        } else {
            // The same search again leaves the list where it is.
            shown = ticket
        }
        if (run == Run.PAGE) pages.load(ticket)
        val text = views.searchField.text.toString()
        val chosen = filters
        if (text.isEmpty() && !chosen.active) {
            browser.restoreFolderList()
            return
        }
        val state = SearchIndex.state
        if (state == SearchIndex.State.NONE) {
            pane.display(Listing(null, PackedList(ByteArray(8))))
            views.showMessage(R.string.indexing)
            return
        }
        val previous = pane.adapter.listing.takeIf { it.isResults }
        val width = pane.adapter.rowWidth()
        // Only the rows that will be on screen hold up the results.
        val height = views.bodyHeight
        val onScreen = if (height <= 0) FIRST_ROWS
            else minOf(FIRST_ROWS, height / pane.adapter.rowHeight + 2)
        // For a keystroke, the frame that shows the letter waits a moment for the results, so
        // that both are in it. Otherwise they are one frame behind.
        val early = if (typed != null && views.root.isAttachedToWindow) {
            ArrayBlockingQueue<Runnable>(1)
        } else null
        val posted = Perf.now()
        val pace = if (typed != null) FrameInterval(activity) else null
        val first = if (run == Run.NEW || previous == null) 0
            else maxOf(0, views.layout.findFirstVisibleItemPosition())
        val request = Request(ticket, run, pages.limit, first, typed, text, chosen.active, state,
            narrowed(chosen), previous, width, onScreen, screenful(), insideSearch.wanted(text, chosen),
            early, posted, pace)
        Work.search.post { make(request) }
        if (early == null) return
        val found = early.poll(SEARCH_WAIT_MS, TimeUnit.MILLISECONDS) ?: return
        waiting = true
        found.run()
        waiting = false
    }

    /** How many results [chosen] would show, told to [done] later: null if it wouldn't search. */
    private fun count(chosen: SearchFilters, done: (found: Int?, more: Boolean) -> Unit) {
        cancel()
        val ticket = ++Work.searchTicket
        val text = views.searchField.text.toString()
        if (text.isEmpty() && !chosen.active || SearchIndex.state == SearchIndex.State.NONE) {
            return done(null, false)
        }
        val narrowed = narrowed(chosen)
        val screenful = screenful()
        Work.search.post {
            if (ticket != Work.searchTicket) return@post
            val query = text.toByteArray()
            var found = exact(query, ticket, narrowed, SEARCH_LIMIT)
            var total = found.count
            var more = total >= SEARCH_LIMIT
            if (more) {
                // All of them, unless only reading every file could tell.
                val all = counted(query, ticket, narrowed)
                if (all >= total) {
                    total = all
                    more = false
                }
            } else if (!isBlank(text) && (total < screenful || Origins.any)) {
                val split = IntArray(1)
                val similar = similar(query, ticket, narrowed, total, screenful, split, SEARCH_LIMIT)
                found = combined(found, similar, 0, split[0], emptyList()).list
                total = found.count
            }
            if (!more && insideSearch.wanted(text, chosen)) {
                val hits = inside(text, ticket, narrowed)
                total = withInside(Listing(null, found), hits).list.count +
                    total - found.count
            }
            Work.main.post {
                if (ticket == Work.searchTicket) done(total, more)
            }
        }
    }

    /** The number of results with no limit, or -1 if it can't be told cheaply. */
    private fun counted(query: ByteArray, ticket: Int, narrowed: Narrowed?) =
        if (narrowed != null && narrowed.bounds.isNotEmpty()) -1
        else NativeCore.indexCount(query, ticket, narrowed?.types ?: 0,
            narrowed?.paths ?: ByteArray(0), narrowed?.hidden ?: true)

    private fun exact(query: ByteArray, ticket: Int, narrowed: Narrowed?, limit: Int) = PackedList(
        if (narrowed == null) NativeCore.indexSearch(query, limit, ticket)
        else NativeCore.indexSearchFiltered(query, limit, ticket, narrowed.types,
            narrowed.paths, narrowed.bounds, narrowed.order, narrowed.hidden))

    private fun similar(
        query: ByteArray, ticket: Int, narrowed: Narrowed?, exact: Int, screenful: Int,
        split: IntArray, limit: Int,
    ) = PackedList(NativeSearch.similar(query, limit, ticket, narrowed?.types ?: 0,
        narrowed?.paths ?: ByteArray(0), narrowed?.bounds ?: LongArray(0), exact, screenful,
        split))

    /** Looks the request up and lays out its first rows, on the search thread. */
    private fun make(request: Request) {
        val ticket = request.ticket
        if (ticket != Work.searchTicket) return
        val start = Perf.now()
        val query = request.text.toByteArray()
        // The index leaves the recycle bin out.
        val packed = exact(query, ticket, request.narrowed, request.limit)
        val nativeMs = Perf.ms(start)
        val laying = Perf.now()
        val words = Highlight.words(request.text)
        // Looked for afterwards, so that the frame with the letter never waits for it.
        val more = packed.error == 0 && !isBlank(request.text) &&
            (packed.count < request.screenful || Origins.any)
        if (more) Work.search.post { lookFurther(request, packed, words) }
        // Run again in place, only the whole answer is shown, or the similar names would blink.
        if (more && request.run == Run.QUIET) return
        if (more && packed.count == 0) {
            // Nothing to show yet: what is on screen stays, and the keystroke stops waiting.
            request.early?.offer(Runnable {})
            return
        }
        // The similar names there were stay until the new ones are found, so they don't blink.
        val before = request.previous
        val results = if (more && packed.count < request.screenful && before != null &&
            before.similarFrom >= 0) {
            combined(packed, before.list, before.extraFrom,
                before.similarFrom - before.extraFrom, words,
                before.inside?.from ?: before.list.count)
        } else Listing(null, packed, words)
        results.more = packed.error == 0 && packed.count >= request.limit
        deliver(request, results, start, nativeMs, laying, second = false,
            pending = request.inside && !results.more)
        // With a second look coming, it is after that.
        if (!more) lookInside(request, results)
        // Counted after they are on their way, so that they never wait for it.
        if (results.more) Work.search.post { count(request, query) }
    }

    /** Fills in the title's true total, on the search thread. */
    private fun count(request: Request, query: ByteArray) {
        if (request.ticket != Work.searchTicket) return
        val all = counted(query, request.ticket, request.narrowed)
        if (all < 0) return
        Work.main.post {
            if (request.ticket != Work.searchTicket || !searching || activity.isDestroyed) return@post
            total = all
            if (topBar.showingResults() && !actions.selection.selecting) topBar.showResultsHeader()
        }
    }

    /**
     * Newest or largest order for one of the second look's two sections, which come best first.
     * Reads each file's time and size, on the search thread.
     */
    private fun ordered(found: PackedList, split: Int, order: Int): PackedList {
        if (order == ResultOrder.BEST.ordinal || found.count < 2) return found
        val values = LongArray(found.count * 2)
        val read = NativeCore.statEntries(root, found.bytes, 0, found.count, values)
        if (read < found.count) return found
        val keys = LongArray(found.count) {
            val folder = found.type(it) == PackedList.DIRECTORY
            when {
                order == ResultOrder.NEWEST.ordinal -> values[it * 2 + 1]
                folder -> -1
                else -> values[it * 2]
            }
        }
        val places = highestFirst(keys, 0, split) + highestFirst(keys, split, found.count)
        return PackedList(packList(places.map(found::entry),
            ByteArray(places.size) { found.type(places[it]).toByte() }))
    }

    /** Adds what only similar names or a file's origin can find, on the search thread. */
    private fun lookFurther(request: Request, exact: PackedList, words: List<String>) {
        if (request.ticket != Work.searchTicket) return
        val start = Perf.now()
        val split = IntArray(1)
        var found = similar(request.text.toByteArray(), request.ticket, request.narrowed,
            exact.count, request.screenful, split, request.limit)
        if (request.ticket != Work.searchTicket) return
        val nativeMs = Perf.ms(start)
        Perf.log("similar ms=$nativeMs matches=${found.count}")
        // Already on screen as they are.
        if (request.run != Run.QUIET && found.count == 0 && exact.count > 0 &&
            (request.previous?.similarFrom ?: -1) < 0) {
            val asShown = Listing(null, exact, words)
            asShown.more = exact.count >= request.limit
            lookInside(request, asShown)
            return
        }
        request.narrowed?.let { found = ordered(found, split[0], it.order) }
        val results = combined(exact, found, 0, split[0], words)
        results.more = exact.count >= request.limit
        deliver(request, results, start, nativeMs, Perf.now(), second = true,
            pending = request.inside && !results.more)
        lookInside(request, results)
        // Its exact results weren't delivered by themselves, which is where they are counted.
        if (request.run == Run.QUIET && results.more) count(request, request.text.toByteArray())
    }

    /** What is inside PDFs, which [named] is then followed by. Any thread posts it. */
    private fun lookInside(request: Request, named: Listing) {
        // Under a page still to be loaded, they would be in its way.
        if (!request.inside || named.more || named.list.error != 0) return
        insideSearch.post post@{
            if (request.ticket != Work.searchTicket) return@post
            val start = Perf.now()
            val hits = inside(request.text, request.ticket, request.narrowed)
            if (request.ticket != Work.searchTicket) return@post
            val nativeMs = Perf.ms(start)
            val results = withInside(named, hits)
            Perf.log("insideSearch ms=$nativeMs matches=${results.list.count - named.list.count}")
            deliver(request, results, start, nativeMs, Perf.now(), second = true,
                pending = false, rows = pane.insideRows)
        }
    }

    private fun inside(text: String, ticket: Int, narrowed: Narrowed?) = insideSearch.find(
        text, ticket, narrowed?.types ?: 0, narrowed?.paths ?: ByteArray(0),
        narrowed?.bounds ?: LongArray(0), narrowed?.order ?: ResultOrder.BEST.ordinal)

    /** Lays out the first rows of [results] and hands them to the main thread. */
    private fun deliver(request: Request, found: Listing, start: Long, nativeMs: String,
        laying: Long, second: Boolean, pending: Boolean, rows: RowFactory = pane.searchRows) {
        val results = if (pending) carriedInside(found, request.previous) else found
        val ticket = request.ticket
        // What earlier keystrokes' rows read, so that their lines don't change twice.
        if (foundStats.isNotEmpty() && results.list.count > 0) {
            for (i in 0 until results.list.count) {
                foundStats[keyOf(results.path(i))]?.let { results.setStats(i, it, 1) }
            }
        }
        val from = minOf(request.first, maxOf(0, results.list.count - request.onScreen))
        rows.prepare(results, from, from + request.onScreen, request.width, request.previous) {
            ticket == Work.searchTicket
        }
        val made = Made(results, start, nativeMs, Perf.ms(laying), Perf.now(), second, pending)
        // Run by whichever of the two gets it first, on the main thread.
        var applied = false
        val apply = Runnable {
            if (!applied) {
                applied = true
                show(request, made)
            }
        }
        if (!second) request.early?.offer(apply)
        Work.main.post(apply)
    }

    /** Puts a request's results on screen, unless it has been overtaken. */
    private fun show(request: Request, made: Made) {
        val applying = Perf.now()
        val inWait = waiting
        if (request.ticket != Work.searchTicket || !searching || activity.isDestroyed) return
        val results = made.results
        val old = pane.adapter.listing
        val wasResults = old.isResults
        // A selection started while these were being made: the list stays as it is, unless this
        // only adds under it.
        val adds = request.run == Run.PAGE && wasResults && results.startsWith(old)
        if (!adds && (request.typed == null || made.second) && actions.selection.holdSearch()) return
        if (request.run == Run.QUIET && wasResults) {
            // An empty list may still be saying that the index is being made.
            if (results.list.count > 0 && results.sameEntries(old)) {
                old.more = results.more
                // Their sizes and dates may not be what they were.
                pane.loading.refresh()
                if (topBar.showingResults()) topBar.showResultsHeader()
                return
            }
            // Nothing changes under a finger, or a list on its way somewhere.
            if (views.touching || views.list.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                Work.main.postDelayed({ show(request, made) }, STILL_MS)
                return
            }
        }
        Perf.frame.reset()
        if (request.run != Run.NEW && wasResults) results.carryByPath(old)
        // The entry at the top stays there.
        val top = if (request.run == Run.QUIET && wasResults) {
            views.layout.findFirstVisibleItemPosition()
        } else -1
        val offset = views.layout.findViewByPosition(top)
            ?.let { views.layout.getDecoratedTop(it) - views.list.paddingTop } ?: 0
        val anchor = if (top > 0 && top < old.list.count) keyOf(old.path(top)) else null
        pane.display(results)
        if (anchor != null) {
            var at = 0
            while (at < results.list.count && keyOf(results.path(at)) != anchor) at++
            if (at < results.list.count) views.layout.scrollToPositionWithOffset(at, offset)
        }
        // Adding to what a search already shows leaves the list where it is.
        if (shown != request.ticket &&
            (!wasResults || views.list.canScrollVertically(-1))) views.list.scrollToPosition(0)
        shown = request.ticket
        shownFor = key()
        if (request.run == Run.PAGE && !made.pending) {
            pages.arrived()
        }
        // After this frame, what the new results don't know yet is read.
        views.list.onNextFrameCommitted {
            pane.loading.loadDetails()
            pane.adapter.thumbnails = true
            pane.adapter.loadThumbnails()
        }
        val message = when {
            results.list.error != 0 -> R.string.search_failed
            results.list.count > 0 -> null
            // Nothing is said until what is inside files has been looked through.
            made.pending -> 0
            request.state == SearchIndex.State.FAILED -> R.string.index_failed
            else -> R.string.no_results
        }
        if (message == R.string.no_results) {
            if (request.filtered) views.showEmpty(Empties.filtered, ::clearFilters)
            else views.showEmpty(Empties.search)
        } else views.showMessage(message.takeIf { it != 0 })
        if (request.typed != null && !made.second) {
            log(request, request.typed, made, applying, request.early != null && inWait)
        }
        // The rest of the first rows, for when the keyboard closes or the list scrolls.
        Work.text.removeCallbacksAndMessages(null)
        Work.text.postDelayed(
            { pane.aheadRows.prepare(results, request.onScreen, FIRST_ROWS, request.width) },
            REST_AFTER_MS)
    }

    private fun log(request: Request, typed: Long, made: Made, applying: Long, waited: Boolean) {
        val applyEnd = Perf.now()
        views.list.onNextFrameTimed { drawStart, committedAt ->
            val line = ("keystroke ms=${Perf.ms(typed, committedAt)}" +
                " setup=${Perf.ms(typed, request.posted)}" +
                " queue=${Perf.ms(request.posted, made.start)}" +
                " native=${made.nativeMs} prepare=${made.prepareMs}" +
                " hand=${Perf.ms(made.ready, applying)} apply=${Perf.ms(applying, applyEnd)}" +
                " frame=${Perf.ms(applyEnd, drawStart)}" +
                " draw=${Perf.ms(drawStart, committedAt)} waited=$waited" +
                " matches=${made.results.list.count} ${Perf.frame.fields()}")
            request.pace?.then { Perf.log("$line $it") }
        }
    }
}
