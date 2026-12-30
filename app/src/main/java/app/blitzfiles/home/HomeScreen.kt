package app.blitzfiles.home

import app.blitzfiles.view.Opener
import app.blitzfiles.view.Source
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import app.blitzfiles.BuildConfig
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.Startup
import app.blitzfiles.browse.TopBar
import app.blitzfiles.design.Choice
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.search.Search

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
            onOpenBin = actions.bin::openBin,
            onOther = ::showOther,
        ).also {
            view = it
            it.show(HomeStore.cached(activity))
        }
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
        if (views.homeShown && !search.searching) HomeStore.refresh(activity)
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
