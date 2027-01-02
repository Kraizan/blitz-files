package app.blitzfiles.home

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import app.blitzfiles.BuildConfig
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.HOME
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.Startup
import app.blitzfiles.browse.TopBar
import app.blitzfiles.collections.CollectionActions
import app.blitzfiles.collections.Collections
import app.blitzfiles.collections.CollectionsScreen
import app.blitzfiles.collections.HomeCollection
import app.blitzfiles.collections.Suggestions
import app.blitzfiles.archive.isArchiveName
import app.blitzfiles.collections.SuggestionScreen
import app.blitzfiles.core.DOT
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.Work
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.About
import app.blitzfiles.design.Choice
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.external.Modes
import app.blitzfiles.favourites.Favourite
import app.blitzfiles.favourites.Favourites
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.ops.Session
import app.blitzfiles.search.Search
import app.blitzfiles.view.Opener
import app.blitzfiles.view.Source
import app.blitzfiles.volumes.HomeVolumes

/** A test build takes made-up storage numbers from the intent that starts it. */
fun Context.takeMadeUpStorage(intent: Intent) {
    if (BuildConfig.TEST_LABEL.isEmpty()) return
    intent.getStringExtra("storage")?.let {
        HomeStore.cached(this)
        HomeStore.makeUp(it)
    }
}

/** Home: its view, made when first shown, and the counting of its numbers. */
class HomeScreen(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val files: FileActions,
    private val browser: Browser,
    private val lister: Lister,
    private val search: Search,
    private val actions: Actions,
    private val opener: Opener,
) {
    lateinit var topBar: TopBar
    lateinit var startup: Startup

    private var view: HomeView? = null

    val collections by lazy {
        CollectionActions(activity, views, files, browser).also { it.onChanged = ::changed }
    }

    private val suggestions: SuggestionScreen by lazy {
        SuggestionScreen(activity, views, root, onOpenFile = ::check, onShown = {
            actions.render()
            topBar.update()
        }) {
            // The user's own answer: home and the list may follow it.
            view?.showSuggestions(suggested())
            changed()
        }.also { actions.review = it }
    }

    /** A suggested file, to see what it is. Back returns to the suggestion. */
    private fun check(path: ByteArray) {
        // An archive opens as a folder, which the suggestion would cover.
        if (isArchiveName(path)) suggestions.close()
        if (!opener.openFile(path)) files.open(path)
    }

    private fun suggested() =
        if (Modes.active || Session.pick != null) emptyList() else Suggestions.home()

    val collectionsScreen by lazy {
        CollectionsScreen(activity, collections, { suggestions.open() }, {
            actions.renderDock()
            browser.back.sync()
        }) {
            if (it.search != null) search.openSaved(it.id)
            else browser.openFolder(collectionPlace(it.id))
        }
    }

    /** The row of collections as last read from its file, or null before that. */
    private var row: List<HomeCollection>? = null

    /** Puts home on screen. */
    fun appear() {
        // Waits for the preload, which also reads the favourites and the saved volumes.
        val saved = HomeStore.cached(activity)
        val shown = view ?: HomeView(
            activity, root,
            onOpenPlace = browser::openFolder,
            onPress = lister::startPrefetch,
            onPressAbort = lister::dropPrefetch,
            onOpenFile = { path ->
                val shown = view
                val source = Source({ shown?.cardBox(it) }, { shown?.reveal(it) })
                if (!opener.openRecent(path, shown?.recent().orEmpty(), source)) files.open(path)
            },
            onSelect = browser::selectRecent,
            onFavourite = ::openFavourite,
            onForget = ::askToForget,
            onFree = { if (!Modes.active) actions.cleanup.open() },
            shortcuts = places(),
            onOther = ::showOther,
            onCollection = ::openCollection,
            onCollectionHeld = { collections.menu(it.id) },
            onSuggestion = { suggestions.open(it) },
        ).also {
            view = it
            it.show(saved)
        }
        shown.showPlaces(places())
        shown.showFavourites(Favourites.shown())
        // Room for the row is settled before home is on screen, from whether there was one.
        shown.reserveCollections(row?.isNotEmpty() ?: HomeStore.collectionsExpected)
        row?.let(shown::showCollections)
        // Only here, before home is on screen: what is worked out meanwhile waits for next time.
        val offered = suggested()
        shown.showSuggestions(offered)
        if (offered.isNotEmpty()) Work.collections.execute {
            Suggestions.seen(activity.applicationContext, offered)
        }
        views.showHome(shown.view)
        topBar.update()
        if (startup.started) {
            // Not in the frame that goes back.
            views.root.onNextFrameCommitted {
                if (activity.isDestroyed || !views.homeShown) return@onNextFrameCommitted
                shown.loadThumbnails()
                refresh()
                readCollections()
            }
        }
    }

    /** Reads the small file of the row, off the main thread. */
    fun readCollections() {
        val context = activity.applicationContext
        Work.collections.execute {
            val read = Collections.home(context)
            Work.main.post {
                if (activity.isDestroyed) return@post
                row = read
                view?.reserveCollections(read.isNotEmpty())
                view?.showCollections(read)
            }
        }
    }

    private fun openCollection(collection: HomeCollection) {
        if (!collection.saved) return browser.openFolder(collectionPlace(collection.id))
        collections.opened(collection.id)
        search.openSaved(collection.id)
    }

    /** The user has changed a collection: what names it follows. */
    private fun changed() {
        if (browser.showingCollections) collectionsScreen.refresh()
        readCollections()
        Suggestions.later(activity)
        if (!views.homeShown) topBar.update()
    }

    /** Files of [id] that had gone have been found. */
    fun found(id: String) {
        if (browser.showingCollections) collectionsScreen.refresh()
        else if (browser.folder?.place?.contentEquals(collectionPlace(id)) == true) browser.reload()
    }

    /** Internal storage, each card and drive, and the recycle bin. */
    private fun places(): List<HomePlace> = buildList {
        add(HomePlace(R.drawable.ic_storage, activity.getString(R.string.internal_storage),
            root, R.id.home_storage))
        for (volume in HomeVolumes.shown(activity)) {
            add(HomePlace(R.drawable.ic_storage, volume.label, volume.root.toByteArray(),
                detail = activity.getString(R.string.volume_free,
                    Formatter.formatShortFileSize(activity, volume.free))))
        }
        // Nothing in the bin is for another app, and nothing there is deleted on its behalf.
        if (!Modes.active) add(HomePlace(R.drawable.ic_delete,
            activity.getString(R.string.recycle_bin), open = actions.bin::openBin))
        if (!Modes.active && Session.pick == null) add(HomePlace(R.drawable.ic_free_up,
            activity.getString(R.string.free_up_space), id = R.id.home_free_up,
            open = actions.cleanup::open))
    }

    /** A card or drive has come, gone or changed, and with it which favourites are there. */
    fun volumesChanged() {
        view?.showPlaces(places())
        Favourites.check(activity) { view?.showFavourites(Favourites.shown()) }
    }

    /** The numbers have been counted again. */
    fun numbersChanged() {
        view?.show(HomeStore.data)
    }

    /** Files have left their places; their recent cards go at once. */
    fun forget(keys: Set<String>) {
        view?.forget(keys)
    }

    fun loadThumbnails() {
        view?.loadThumbnails()
    }

    /**
     * Counts home's numbers again, while home is what is being looked at: never while a folder
     * opens or a search is typed.
     */
    fun refresh() {
        if (!views.homeShown || search.searching) return
        if (startup.started) readCollections()
        HomeStore.refresh(activity)
        Favourites.check(activity) { view?.showFavourites(Favourites.shown()) }
    }

    private fun openFavourite(favourite: Favourite) {
        if (favourite.folder) return browser.openFolder(favourite.path)
        val path = String(favourite.path, Charsets.UTF_8)
        val others = Favourites.shown().filter { !it.folder }.map { String(it.path, Charsets.UTF_8) }
        if (!opener.openRecent(favourite.path, others, Source({ null }))) files.open(favourite.path)
    }

    private fun askToForget(favourite: Favourite) {
        val name = String(nameIn(favourite.path), Charsets.UTF_8)
        views.sheets.ask(activity.getString(R.string.remove_favourite), About(
            if (favourite.folder) ICON_FOLDER else iconFor(name), name),
            activity.getString(R.string.remove_favourite_message),
            Choice(activity.getString(R.string.show_in_folder), filled = true) {
                browser.showInFolder(favourite.path)
            },
            Choice(activity.getString(R.string.remove)) {
                Favourites.remove(activity, listOf(favourite.path))
                view?.showFavourites(Favourites.shown())
            })
    }

    /** What the map's one area that lists nothing, apps and system, stands for. */
    private fun showOther(size: String) {
        views.sheets.ask(
            listOf(activity.getString(R.string.apps_system), size).filter { it.isNotEmpty() }.joinToString(DOT),
            null, activity.getString(R.string.apps_about),
            Choice(activity.getString(R.string.storage_settings)) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
                } catch (e: ActivityNotFoundException) {
                    activity.startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }, dismissal = R.string.close)
    }
}
