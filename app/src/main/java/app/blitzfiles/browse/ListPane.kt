package app.blitzfiles.browse

import app.blitzfiles.view.Opener
import android.app.Activity
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.listWidth
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.preview.RowLoading
import app.blitzfiles.search.Search
import app.blitzfiles.search.SimilarHeading
import app.blitzfiles.search.nearEnd

/** The list on screen: its adapter and fast scroller, and the rows made for it off this thread. */
class ListPane(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val files: FileActions,
) {
    lateinit var actions: Actions
    lateinit var browser: Browser
    lateinit var lister: Lister
    lateinit var search: Search
    lateinit var topBar: TopBar
    lateinit var opener: Opener

    /** What is read for the rows as they come into view. */
    val loading = RowLoading(activity, views, root, this)

    private val adapterPart = lazy(LazyThreadSafetyMode.NONE) { makeAdapter() }
    val adapter by adapterPart

    /** Whether the adapter has been needed yet. */
    val made get() = adapterPart.isInitialized()

    /** One for each thread that lays rows out. */
    private val art by lazy { TypeArt(activity) }
    val listRows by lazy { RowFactory(activity, root, art) }
    val searchRows by lazy { RowFactory(activity, root, art) }
    val insideRows by lazy { RowFactory(activity, root, art) }
    val aheadRows by lazy { RowFactory(activity, root, art) }
    val sortRows by lazy { RowFactory(activity, root, art) }
    var fast: FastScroll? = null
        private set

    private fun makeAdapter(): FileListAdapter {
        val made = FileListAdapter(
            activity, views.list, RowFactory(activity, root, art),
            onOpen = { listing, i ->
                if (listing.isResults) search.used()
                if (listing.list.type(i) == PackedList.DIRECTORY) browser.openFolder(listing.path(i))
                else if (listing.archive != null) actions.archive.open(listing, i)
                else if (!opener.openEntry(listing, i)) files.open(listing.path(i))
            },
            selection = actions.selection,
            onPress = { lister.startPrefetch(it) },
            onPressAbort = { lister.dropPrefetch() },
        )
        views.list.adapter = made
        views.list.addItemDecoration(DayHeaders(activity) { made.listing })
        views.list.addItemDecoration(SimilarHeading(activity) { made.listing })
        follow(made)
        actions.selection.listCreated(views.list)
        // A taller list, such as after the keyboard closes, reveals rows without scrolling.
        views.list.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) v.post {
                loading.loadDetails()
                fast?.update()
            }
        }
        fast = FastScroll(activity, views, made) {
            loading.loadDetails()
            made.loadThumbnails()
            // A drag of the thumb scrolls without the list's states.
            if (!made.dragging) made.scrollStateChanged(RecyclerView.SCROLL_STATE_IDLE)
        }
        return made
    }

    /** What happens as the list scrolls. */
    private fun follow(made: FileListAdapter) {
        views.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                made.scrollStateChanged(newState)
                // A drag, which a finger held still never starts.
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && search.searching) {
                    views.hideKeyboard()
                }
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    loading.loadDetails()
                    adapter.loadThumbnails()
                }
            }

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                loading.prepareAhead(dy)
                fast?.scrolled(dy)
                made.scrolled(dy)
                if (dy > 0 && made.listing.more && nearEnd(
                        views.layout.findLastVisibleItemPosition(), made.listing.list.count)) {
                    // Not from inside the list's own layout, which it would change.
                    recyclerView.post(search::loadMore)
                }
            }
        })
    }

    /** The width a row is laid out to, whether or not there is a list yet. */
    fun width() = if (made) adapter.rowWidth() else activity.listWidth()

    val scrolling get() = made && views.list.scrollState != RecyclerView.SCROLL_STATE_IDLE

    fun redrawSelection() {
        if (made) adapter.selectionChanged()
    }

    private var mark: RecyclerView.ItemDecoration? = null

    /** Marks the row of [path] for a moment. It is drawn over the list, so nothing moves. */
    fun flash(path: ByteArray) {
        mark?.let(views.list::removeItemDecoration)
        val next = Flash(activity, path)
        mark = next
        views.list.addItemDecoration(next)
        views.list.postDelayed({ views.list.removeItemDecoration(next) }, FLASH_MS)
    }

    /** Puts [listing] on screen. */
    fun display(listing: Listing) {
        actions.selection.showing(listing)
        views.setGrid(listing.grid)
        loading.restart()
        adapter.show(listing)
        views.showList()
        listing.dir?.takeIf { listing.archive == null }?.let { loading.addUp(listing, it) }
        if (topBar.showingResults() && !actions.selection.selecting) topBar.showResultsHeader()
        fast?.reset()
    }
}
