package app.blitzfiles.home

import app.blitzfiles.view.Opener
import app.blitzfiles.view.Source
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
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.Startup
import app.blitzfiles.browse.TopBar
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.About
import app.blitzfiles.design.Choice
import app.blitzfiles.favourites.Favourite
import app.blitzfiles.favourites.Favourites
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.search.Search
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
            onFree = { actions.cleanup.open() },
            shortcuts = places(),
            onOther = ::showOther,
        ).also {
            view = it
            it.show(saved)
        }
        shown.showPlaces(places())
        shown.showFavourites(Favourites.shown())
        views.showHome(shown.view)
        topBar.update()
        if (startup.started) {
            // Not in the frame that goes back.
            views.root.onNextFrameCommitted {
                if (activity.isDestroyed || !views.homeShown) return@onNextFrameCommitted
                shown.loadThumbnails()
                refresh()
            }
        }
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
        add(HomePlace(R.drawable.ic_delete, activity.getString(R.string.recycle_bin),
            open = actions.bin::openBin))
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
            Choice(activity.getString(R.string.remove)) {
                Favourites.remove(activity, listOf(favourite.path))
                view?.showFavourites(Favourites.shown())
            })
    }

    /** What the map's one area that lists nothing, apps and system, stands for. */
    private fun showOther(size: String) {
        views.sheets.ask(
            listOf(activity.getString(R.string.apps_system), size).filter { it.isNotEmpty() }.joinToString(" \u00b7 "),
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
