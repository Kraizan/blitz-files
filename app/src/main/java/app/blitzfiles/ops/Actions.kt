package app.blitzfiles.ops

import android.app.Activity
import app.blitzfiles.archive.ArchiveActions
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.ListPane
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.TopBar
import app.blitzfiles.cleanup.Cleanup
import app.blitzfiles.cleanup.CleanupStore
import app.blitzfiles.collections.SuggestionScreen
import app.blitzfiles.search.Search

/**
 * What can be done with files, each job in its own part, and which of their bars the dock holds.
 * Their state is in [Session] and [Operations], which outlive the activity. Main thread only.
 */
class Actions(
    private val activity: Activity, private val views: BrowserViews, root: ByteArray,
    private val files: FileActions,
) {
    private val subjects = SheetSubjects(activity, views, root)
    private val clashes = Clashes(activity, views, root)
    val selection = SelectionActions(activity, views, root, files, subjects)
    val naming = NameActions(activity, views, root, clashes, subjects)
    val picker = DestinationPicker(activity, views, root, clashes, subjects)
    val bin = BinActions(activity, views, root, files, clashes, subjects)
    val results = OperationMessages(activity, views)
    val archive by lazy { ArchiveActions(activity, views, this, files) }

    lateinit var topBar: TopBar
    private lateinit var browser: Browser

    /** The screen of suggested collections, once there is one. */
    var review: SuggestionScreen? = null
    private val openReview get() = review?.takeIf { it.showing }

    /** Made when first needed. */
    private var freeing: Cleanup? = null
    val cleanup: Cleanup
        get() = freeing ?: Cleanup(activity, views, this, browser).also { freeing = it }

    /** The cleanup, only while it is open. */
    val openCleanup get() = if (CleanupStore.open) cleanup else null

    /** Gives each part the others and the parts of the screen it calls on. */
    fun connect(
        pane: ListPane, lister: Lister, browser: Browser, search: Search, topBar: TopBar,
    ) {
        this.topBar = topBar
        this.browser = browser
        selection.actions = this
        selection.pane = pane
        selection.lister = lister
        selection.browser = browser
        selection.search = search
        selection.topBar = topBar
        naming.actions = this
        naming.browser = browser
        picker.actions = this
        picker.browser = browser
        bin.actions = this
        bin.browser = browser
        results.actions = this
        results.browser = browser
    }

    fun start() {
        results.listen()
        render()
    }

    fun destroy() {
        selection.stop()
        results.stop()
        freeing?.destroy()
    }

    fun renderDock() {
        val pick = Session.pick
        views.setDockBar(when {
            // Settings has nothing to search.
            views.pageShown -> views.noBar
            openReview != null -> openReview?.bar ?: views.noBar
            naming.naming -> naming.bar()
            pick != null -> picker.bar(pick)
            // With nothing selected there is nothing to do, and the list has the room.
            Session.binOpen && bin.idle -> views.noBar
            Session.binOpen -> bin.bar()
            openCleanup?.showing == true -> views.noBar
            browser.showingCollections && Session.collectionsPicked.isNotEmpty() ->
                browser.home.collectionsScreen.bar
            selection.selectionShown -> selection.bar()
            else -> null
        })
    }

    /** Brings the dock, the status and the recycle bin in line with the state. */
    fun render() {
        views.showOverlay(when {
            bin.inBin -> bin.view()
            openReview != null -> openReview?.view
            browser.showingCollections -> browser.home.collectionsScreen.view
            else -> openCleanup?.overlay()
        })
        renderDock()
        results.renderStatus()
        topBar.updateLine()
    }
}
