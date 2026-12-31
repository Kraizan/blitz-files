package app.blitzfiles.volumes

import android.app.Activity
import app.blitzfiles.browse.FolderSizes
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.TopBar
import app.blitzfiles.core.Volume
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.isWithin
import app.blitzfiles.home.HomeScreen
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Session
import app.blitzfiles.search.Search

/** Keeps the screen true while cards and drives come and go. Main thread only. */
class VolumeWatch(
    private val activity: Activity,
    private val views: BrowserViews,
    private val browser: Browser,
    private val search: Search,
    private val actions: Actions,
    private val topBar: TopBar,
    private val home: HomeScreen,
) {
    private var seen: List<Volume> = Volumes.list
    private val listener: () -> Unit = ::changed

    init {
        Volumes.listen(listener)
        VolumeIndex.onChange = {
            search.forgetStats()
            search.rerun()
        }
    }

    fun stop() {
        Volumes.forget(listener)
        VolumeIndex.onChange = null
    }

    private fun changed() {
        if (activity.isDestroyed) return
        val now = Volumes.list
        val gone = seen.filter { old -> now.none { it.path == old.path } }
        val arrived = now.any { new -> seen.none { it.path == new.path } }
        seen = now
        home.volumesChanged()
        if (gone.isNotEmpty()) actions.openCleanup?.volumesGone(gone.map { it.root })
        val left = gone.firstOrNull { isWithin(browser.target, it.root) }
        if (gone.isNotEmpty()) {
            fun lost(path: ByteArray) = gone.any { isWithin(path, it.root) }
            if (Session.selection.all().any { lost(it.path) }) actions.selection.clearSelection()
            // Nothing is left to copy or move from there.
            Session.pick?.let { pick -> if ((pick.sources + pick.held).any(::lost)) actions.picker.cancelPick() }
            if (left != null) {
                views.hideSheet()
                if (search.searching) search.close(restoreFolder = false)
                browser.goHome()
                views.say(activity.getString(R.string.volume_removed, left.label))
            }
            // Its results go with it, and what its folders held.
            FolderSizes.clear()
            search.forgetStats()
            search.rerun()
        }
        if (gone.isNotEmpty() || arrived) {
            actions.bin.refresh()
            actions.render()
            topBar.update()
            VolumeIndex.refresh()
        }
    }
}
