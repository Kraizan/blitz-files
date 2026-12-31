package app.blitzfiles.browse

import app.blitzfiles.core.Volumes
import android.app.Activity
import android.os.Looper
import android.os.Process
import androidx.profileinstaller.ProfileInstaller
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Work
import app.blitzfiles.core.indexFile
import app.blitzfiles.design.Fonts
import app.blitzfiles.external.Modes
import app.blitzfiles.home.HomeScreen
import app.blitzfiles.home.MapModel
import app.blitzfiles.ops.Actions
import app.blitzfiles.search.Origins
import app.blitzfiles.search.Search

private const val PROFILE_DELAY_MS = 5_000L

/** What waits for the first frame, so that it costs the start nothing. */
class Startup(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val pane: ListPane,
    private val search: Search,
    private val actions: Actions,
    private val home: HomeScreen,
) {
    /** The first frame has been drawn. Nothing is queried before it. */
    var started = false
        private set

    private var indexRequested = false

    /** Told once, when the first screen is up: what can wait starts its own delay here. */
    var onSettled: () -> Unit = {}

    /** Runs after home is the first screen drawn, or the first one after a folder. */
    fun homeDrawn(committedAt: Long) {
        coldStartDone(committedAt, "screen=home map ${MapModel.timing()}")
        home.loadThumbnails()
        // If the user has moved on, it is done on the way back.
        home.refresh()
        warmUp()
    }

    /** Runs after every folder is drawn. The first one also completes startup. */
    fun drawn(committedAt: Long, listing: Listing) {
        val screen = if (listing.category != null) "category" else "folder"
        coldStartDone(committedAt, "screen=$screen entries=${listing.list.count}")
        pane.loading.loadDetails()
        pane.adapter.thumbnails = true
        pane.adapter.loadThumbnails()
    }

    /**
     * Once home is up and nothing else is going on, does what the first folder would otherwise
     * do in its first frame: loads the classes and formats, lays out a first line of text,
     * draws the common marks and makes the header.
     */
    private fun warmUp() {
        Looper.myQueue().addIdleHandler {
            if (!activity.isDestroyed) {
                val start = Perf.now()
                views.prepareHeader()
                val main = Perf.ms(start)
                val width = pane.width()
                val grid = Prefs.grid(activity, root)
                Work.list.execute {
                    val from = Perf.now()
                    pane.listRows.warm(width, grid)
                    Perf.log("warmUp ms=${Perf.ms(from)} main=$main")
                }
            }
            false
        }
    }

    private fun coldStartDone(committedAt: Long, fields: String) {
        started = true
        if (Perf.takeColdStart()) {
            val ms = committedAt / 1_000_000 - Process.getStartElapsedRealtime()
            Perf.log("coldStart ms=$ms $fields font ms=${Fonts.loadMs}")
            activity.reportFullyDrawn()
        }
        if (!indexRequested) {
            indexRequested = true
            // Another process's record of what it is doing is not this one's to take.
            if (!Modes.active) actions.results.started()
            SearchIndex.update(activity.indexFile(), root)
            Origins.refresh(activity)
            Volumes.start(activity)
            installProfile()
            prepareSearch()
            onSettled()
        }
    }

    /**
     * Makes what the first search would otherwise make in its first frame: the chips, and the
     * list the results go into.
     */
    private fun prepareSearch() {
        Looper.myQueue().addIdleHandler {
            if (!activity.isDestroyed) {
                pane.adapter
                search.findSources()
            }
            false
        }
    }

    /** Well after startup. Does nothing if this version's profile is already written. */
    private fun installProfile() {
        val app = activity.applicationContext
        Work.main.postDelayed(
            { Work.home.execute { ProfileInstaller.writeProfile(app) } }, PROFILE_DELAY_MS)
    }
}
