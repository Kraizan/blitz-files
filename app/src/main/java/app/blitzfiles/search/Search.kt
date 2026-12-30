package app.blitzfiles.search

import android.app.Activity
import android.os.Bundle
import android.os.CancellationSignal
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.Empties
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.FIRST_ROWS
import app.blitzfiles.browse.ListPane
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.Menus
import app.blitzfiles.browse.TopBar
import app.blitzfiles.core.FrameInterval
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.design.onNextFrameTimed
import app.blitzfiles.design.windowWidth
import app.blitzfiles.home.HomeStore
import app.blitzfiles.home.queryModified
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Session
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

/** One search as it was asked for. */
private class Request(
    val ticket: Int,
    /** The keystroke's time, or null for a rerun. */
    val typed: Long?,
    val text: String,
    val filters: Int,
    /** The key of the file times to filter by, or -1. */
    val dates: Long,
    val state: SearchIndex.State,
    val sourcePaths: ByteArray?,
    /** The results on screen, whose rows can be used again. */
    val previous: Listing?,
    val width: Int,
    /** The rows that will be on screen. */
    val onScreen: Int,
    /** With fewer exact matches than this, similar names are looked for. */
    val screenful: Int,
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

    var searching = false
        private set

    /** The search filters that are on, as [Filters] numbers them. */
    var filters = 0
        private set
    val chips by lazy(LazyThreadSafetyMode.NONE) { ChipBar(activity, ::toggleFilter) }
    private var sources = 0
    private var sourcesRequested = false
    /** Which file times the engine holds, or -1, and which are being queried. */
    private var datesKey = -1L
    private var loadingKey = -1L
    private var loading: CancellationSignal? = null

    /** (size, mtime) of results already read, by path, while searching. */
    private val foundStats = ConcurrentHashMap<String, LongArray>()

    /** Results are being shown by the keystroke that waited for them. */
    private var waiting = false
    /** The last search whose results went on screen. */
    private var shown = 0

    /** Search results are, or are about to be, what the list shows. */
    val wantsResults
        get() = searching && (views.searchField.text.isNotEmpty() || filters != 0)

    /** Takes what is typed in the field; [typed] is told of each change to it. */
    fun watchField(typed: () -> Unit) {
        views.searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                views.showClear(!s.isNullOrEmpty())
                typed()
                if (searching) search(Perf.now())
            }
        })
        views.searchField.setOnFocusChangeListener { _, focused ->
            if (focused && !searching) open()
        }
        views.searchField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) views.hideKeyboard()
            action == EditorInfo.IME_ACTION_SEARCH
        }
    }

    fun save(state: Bundle) {
        state.putBoolean(STATE_SEARCHING, searching)
        state.putInt(STATE_FILTERS, filters)
        // Kept in memory only: what was searched for is never saved.
        Session.query = views.searchField.text.toString()
    }

    /** Opens search again as [save] left it, if it was open. */
    fun restore(state: Bundle) {
        if (!state.getBoolean(STATE_SEARCHING)) return
        open()
        filters = state.getInt(STATE_FILTERS)
        chips.show(filters, sources)
        views.searchField.setText(Session.query)
        views.searchField.setSelection(views.searchField.text.length)
        if (!actions.selection.selecting) views.searchField.requestFocus()
    }

    fun open() {
        lister.dropPrefetch()
        HomeStore.cancel()
        views.hideSheet()
        if (views.pageShown) menus.closeSettings()
        browser.saveScroll()
        searching = true
        // Before the chips and the keyboard take their room.
        views.searchOverHome = { close(restoreFolder = true) }
        views.setSearching(true)
        topBar.update()
        chips.open(filters, sources)
        if (!actions.selection.selecting) views.showChips(chips.view)
        findSources()
        Origins.refresh(activity)
    }

    private fun toggleFilter(bit: Int) {
        filters = Filters.toggle(filters, bit)
        chips.show(filters, sources)
        search(null)
    }

    private fun clearFilters() {
        filters = 0
        chips.show(filters, sources)
        search(null)
    }

    /** Finds which source folders exist, then makes or completes the chips. */
    fun findSources() {
        if (sourcesRequested) return
        sourcesRequested = true
        val top = String(root, Charsets.UTF_8)
        Work.stat.execute {
            val found = Filters.existingSources(top)
            Work.main.post {
                if (activity.isDestroyed) return@post
                sources = found
                chips.show(filters, sources)
                if (searching) return@post
                // Laid out once now, so that opening search doesn't have to.
                chips.view.measure(
                    View.MeasureSpec.makeMeasureSpec(
                        activity.windowWidth(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            }
        }
    }

    /**
     * Queries MediaStore for the files changed since [since], which is where searches by time get
     * times from, then searches again. Typing without filters never waits for this.
     */
    private fun loadDates(since: Long, hidden: Boolean, key: Long) {
        if (key == loadingKey) return
        loading?.cancel()
        val signal = CancellationSignal()
        loading = signal
        loadingKey = key
        Work.dates.execute {
            if (signal.isCanceled) return@execute
            val start = Perf.now()
            val paths = queryModified(activity.applicationContext, since, hidden, signal)
            if (signal.isCanceled) return@execute
            if (paths != null) NativeCore.indexDates(key, paths)
            Perf.log("filterDates ms=${Perf.ms(start)} entries=${paths?.let { PackedList(it).count }}")
            Work.main.post {
                if (signal.isCanceled || activity.isDestroyed) return@post
                loadingKey = -1
                if (paths == null) {
                    pane.display(Listing(null, PackedList(ByteArray(8))))
                    views.showMessage(R.string.cannot_load_category)
                } else {
                    datesKey = key
                    if (searching) search(null)
                }
            }
        }
    }

    /** Stops whatever is still being read. */
    fun stop() {
        cancel()
        dropDates()
    }

    private fun dropDates() {
        loading?.cancel()
        loading = null
        if (datesKey >= 0 || loadingKey >= 0) NativeCore.indexDates(-1, ByteArray(0))
        datesKey = -1
        loadingKey = -1
    }

    fun close(restoreFolder: Boolean) {
        searching = false
        filters = 0
        views.searchOverHome = null
        views.showChips(null)
        cancel()
        dropDates()
        foundStats.clear()
        views.hideKeyboard()
        views.searchField.text.clear()
        views.searchField.clearFocus()
        views.setSearching(false)
        topBar.update()
        views.showMessage(null)
        if (restoreFolder) browser.restoreFolderList()
    }

    fun forgetStats() = foundStats.clear()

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
        if (searching) search(null)
    }

    /** Runs the query in the field. [typed] is the keystroke time, or null for a rerun. */
    private fun search(typed: Long?) {
        // Only the user's typing moves results that have something selected.
        if (typed == null && actions.selection.holdSearch()) return
        cancel()
        val ticket = ++Work.searchTicket
        val text = views.searchField.text.toString()
        val chosen = filters
        if (text.isEmpty() && chosen == 0) {
            browser.restoreFolderList()
            return
        }
        val state = SearchIndex.state
        if (state == SearchIndex.State.NONE) {
            pane.display(Listing(null, PackedList(ByteArray(8))))
            views.showMessage(R.string.indexing)
            return
        }
        // Until the file times it needs arrive, what is on screen stays.
        val dates = datesFor(chosen, text) ?: return
        val sourcePaths =
            if (chosen == 0) null else Filters.sourcePaths(chosen, String(root, Charsets.UTF_8))
        val previous = pane.adapter.listing.takeIf { it.isResults }
        val width = pane.adapter.rowWidth()
        // Only the rows that will be on screen hold up the results.
        val height = views.bodyHeight
        val onScreen = if (height <= 0) FIRST_ROWS
            else minOf(FIRST_ROWS, height / pane.adapter.rowHeight + 2)
        // Rows that fit a screen without the keyboard, header and field.
        val screenful =
            activity.resources.displayMetrics.heightPixels / pane.adapter.rowHeight - 2
        // For a keystroke, the frame that shows the letter waits a moment for the results, so
        // that both are in it. Otherwise they are one frame behind.
        val early = if (typed != null && views.root.isAttachedToWindow) {
            ArrayBlockingQueue<Runnable>(1)
        } else null
        val posted = Perf.now()
        val pace = if (typed != null) FrameInterval(activity) else null
        val request = Request(ticket, typed, text, chosen, dates, state, sourcePaths, previous,
            width, onScreen, screenful, early, posted, pace)
        Work.search.post { make(request) }
        if (early == null) return
        val found = early.poll(SEARCH_WAIT_MS, TimeUnit.MILLISECONDS) ?: return
        waiting = true
        found.run()
        waiting = false
    }

    /**
     * The key of the file times this search needs, -1 if it needs none, or null while they are
     * being read. They are needed to filter by time, and to list the newest without a query.
     */
    private fun datesFor(chosen: Int, text: String): Long? {
        if (chosen == 0 || (Filters.time(chosen) == 0 && !Filters.isBlank(text))) return -1
        val since = Filters.since(chosen)
        val hidden = Prefs.hidden(activity)
        val key = since * 2 + if (hidden) 1 else 0
        if (key == datesKey) return key
        loadDates(since, hidden, key)
        return null
    }

    /** Looks the request up and lays out its first rows, on the search thread. */
    private fun make(request: Request) {
        val ticket = request.ticket
        if (ticket != Work.searchTicket) return
        val start = Perf.now()
        val query = request.text.toByteArray()
        // The index leaves the recycle bin out.
        val packed = PackedList(
            if (request.sourcePaths == null) NativeCore.indexSearch(query, SEARCH_LIMIT, ticket)
            else NativeCore.indexSearchFiltered(query, SEARCH_LIMIT, ticket,
                Filters.types(request.filters), request.sourcePaths, request.dates))
        val nativeMs = Perf.ms(start)
        val laying = Perf.now()
        val words = Highlight.words(request.text)
        // Looked for afterwards, so that the frame with the letter never waits for it.
        val more = packed.error == 0 && !Filters.isBlank(request.text) &&
            (packed.count < request.screenful || Origins.any)
        if (more) Work.search.post { lookFurther(request, packed, words) }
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
                before.similarFrom - before.extraFrom, words)
        } else Listing(null, packed, words)
        deliver(request, results, start, nativeMs, laying, second = false)
    }

    /** Adds what only similar names or a file's origin can find, on the search thread. */
    private fun lookFurther(request: Request, exact: PackedList, words: List<String>) {
        if (request.ticket != Work.searchTicket) return
        val start = Perf.now()
        val split = IntArray(1)
        val found = PackedList(NativeSearch.similar(request.text.toByteArray(), SEARCH_LIMIT,
            request.ticket, Filters.types(request.filters), request.sourcePaths ?: ByteArray(0),
            request.dates, exact.count, request.screenful, split))
        if (request.ticket != Work.searchTicket) return
        val nativeMs = Perf.ms(start)
        Perf.log("similar ms=$nativeMs matches=${found.count}")
        // Already on screen as they are.
        if (found.count == 0 && exact.count > 0 && (request.previous?.similarFrom ?: -1) < 0) return
        val results = combined(exact, found, 0, split[0], words)
        deliver(request, results, start, nativeMs, Perf.now(), second = true)
    }

    /** Lays out the first rows of [results] and hands them to the main thread. */
    private fun deliver(request: Request, results: Listing, start: Long, nativeMs: String,
        laying: Long, second: Boolean) {
        val ticket = request.ticket
        // What earlier keystrokes' rows read, so that their lines don't change twice.
        if (foundStats.isNotEmpty()) {
            for (i in 0 until results.list.count) {
                foundStats[keyOf(results.path(i))]?.let { results.setStats(i, it, 1) }
            }
        }
        pane.searchRows.prepare(results, 0, request.onScreen, request.width, request.previous) {
            ticket == Work.searchTicket
        }
        val made = Made(results, start, nativeMs, Perf.ms(laying), Perf.now(), second)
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
        // A selection started while these were being made: the list stays as it is.
        if ((request.typed == null || made.second) && actions.selection.holdSearch()) return
        Perf.frame.reset()
        val results = made.results
        val wasResults = pane.adapter.listing.isResults
        pane.display(results)
        // Adding to what a search already shows leaves the list where it is.
        if (shown != request.ticket &&
            (!wasResults || views.list.canScrollVertically(-1))) views.list.scrollToPosition(0)
        shown = request.ticket
        // After this frame, what the new results don't know yet is read.
        views.list.onNextFrameCommitted {
            pane.loading.loadDetails()
            pane.adapter.thumbnails = true
            pane.adapter.loadThumbnails()
        }
        val message = when {
            results.list.error != 0 -> R.string.search_failed
            results.list.count > 0 -> null
            request.state == SearchIndex.State.FAILED -> R.string.index_failed
            else -> R.string.no_results
        }
        if (message == R.string.no_results) {
            if (request.filters != 0) views.showEmpty(Empties.filtered, ::clearFilters)
            else views.showEmpty(Empties.search)
        } else views.showMessage(message)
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
