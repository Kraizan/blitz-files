package app.blitzfiles.browse

import android.app.Activity
import app.blitzfiles.core.Bin
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Perf
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Work
import app.blitzfiles.core.indexFile
import app.blitzfiles.design.onNextFrameCommitted

/**
 * Takes what storage holds that differs from what is on screen, whether another app changed it
 * or time passed while Blitz was away.
 */
internal class OutsideChanges(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val pane: ListPane,
    private val lister: Lister,
    private val browser: Browser,
) {
    private val watch = FolderWatch(activity, ::noticed)

    /**
     * The names still to be read again for a listing, until one that has them replaces it; null
     * for all of them.
     */
    private var unread: Pair<Listing, Set<String>?>? = null

    fun show(watched: Watched) = watch.show(watched)

    fun visible(on: Boolean) = watch.visible(on)

    private fun noticed(names: Set<String>?) {
        if (activity.isDestroyed) return
        // Home's numbers, and Recent on it.
        if (views.homeShown) return browser.home.refresh()
        browser.folder?.dir?.let(FolderSizes::outdated)
        refresh(names)
    }

    /**
     * Looks whether the folder or category on screen is still as storage has it, and takes only
     * what differs, leaving scroll place, selection and order. For coming back to the app, and
     * for changes made while it is open. [touched] names the only entries that can have new
     * contents, or is null if any can.
     */
    fun refresh(touched: Set<String>? = null) {
        // Under the settings page or the recycle bin, the list is left as it is.
        if (views.pageShown || browser.actions.bin.inBin) return
        val shown = browser.folder ?: return pane.loading.refresh()
        val place = shown.place
        // A navigation under way reads storage itself.
        if (place == null || !place.contentEquals(browser.target) || shown.archive != null) return
        val id = lister.navigation
        if (shown.dir != null) {
            val before = unread?.takeIf { it.first === shown }
            val names = if (before == null) touched
                else before.second?.let { old -> touched?.let { old + it } }
            unread = shown to names
            return Work.check.execute { check(shown, id, again = true, names) }
        }
        val category = shown.category ?: return
        Work.check.execute {
            val found = lister.query(category, place) ?: return@execute
            if (found.sameEntries(shown)) return@execute
            Work.main.post {
                browser.whenStill({ id == lister.navigation && browser.folder === shown }) {
                    browser.updateListing(found)
                }
            }
        }
    }

    /**
     * Compares what [shown] was made from with storage, and its stats too if they were kept from
     * an earlier visit. Runs on the checking thread.
     */
    fun check(shown: Listing, id: Int, again: Boolean = false, touched: Set<String>? = null) {
        val dir = shown.dir ?: return
        if (id != lister.navigation || shown.archive != null) return
        val start = Perf.now()
        val found = Bin.listDir(root, dir, shown.flags)
        val changed = !found.bytes.contentEquals(shown.raw.bytes)
        Perf.log("folderVerify ms=${Perf.ms(start)} changed=$changed")
        if (changed) FolderSizes.outdated(dir)
        // [again]: files may have grown or been written since they were read.
        if (!changed && !shown.keptStats && !(again && shown.order.needsStats)) {
            if (again) Work.main.post {
                browser.whenStill({ id == lister.navigation && browser.folder === shown }) {
                    pane.loading.refresh()
                }
            }
            return
        }
        val actual = Sorting.arrange(dir, found, shown.order, shown.flags, useKept = false,
            before = shown, touched = touched) { id != lister.navigation }
        // Totals still being added up rearrange the list themselves, once.
        val differs = actual != null &&
            (changed || !shown.sizesPending && !actual.sameAs(shown))
        if (!changed && !differs) {
            Work.main.post {
                // What was asked about has been read, and is as shown.
                if (unread?.first === shown && unread?.second === touched) unread = null
                // Folder totals that are out of date are added up again.
                if (again && actual?.sizesPending == true && id == lister.navigation &&
                    browser.folder === shown) {
                    shown.sizesPending = true
                    browser.addUpAgain()
                }
            }
            return
        }
        Work.main.post {
            if (activity.isDestroyed) return@post
            if (differs) {
                fun apply() {
                    if (actual!!.list.error != 0) browser.cannotOpen(dir, browser.fallback)
                    else browser.updateListing(actual)
                    if (again) pane.loading.refresh()
                }
                // As it opens there is nothing to wait for.
                if (again) browser.whenStill({ id == lister.navigation }, ::apply)
                else if (id == lister.navigation) apply()
            }
            // The index is out of date even if the user has since moved on.
            views.root.onNextFrameCommitted {
                pane.loading.loadDetails()
                if (changed) SearchIndex.outdated(activity.indexFile(), root)
            }
        }
    }
}
