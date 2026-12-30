package app.blitzfiles.browse

import app.blitzfiles.core.Volumes
import android.app.Activity
import app.blitzfiles.R
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.design.title
import app.blitzfiles.home.Category
import app.blitzfiles.ops.Actions
import app.blitzfiles.search.Filters
import app.blitzfiles.search.SEARCH_LIMIT
import app.blitzfiles.search.Search

/** The title and the line under it, the sort and view buttons, and the chips that go with them. */
class TopBar(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val pane: ListPane,
    private val browser: Browser,
    private val search: Search,
    private val actions: Actions,
) {
    private val recentChips by lazy {
        RecentChips(activity) { browser.openFolder(it.place) }
    }

    fun update() {
        if (search.searching) views.showChips(if (actions.selection.selectionShown) null else search.chips.view)
        else showRecentChips()
        if (actions.selection.header()) {
            actions.render()
            return
        }
        val place = browser.folder?.place ?: if (views.homeShown) HOME else browser.target
        val away = place.isNotEmpty()
        if (showingResults()) {
            showResultsHeader()
        } else {
            // What was on screen keeps its title until there are results.
            views.showHeader(away && !views.pageShown && !coveredByCleanup)
            if (views.headerShown) {
                val listed = browser.folder?.takeIf { it.place.contentEquals(place) }?.list
                views.showPath(root, place.takeIf { Category.at(it) == null },
                    listed != null && browser.folder?.archive == null && (0 until listed.count).any {
                        listed.type(it) != PackedList.DIRECTORY
                    })
                views.title.title(nameOf(place))
                updateLine()
                updateTools()
            }
        }
        actions.render()
    }

    /** "Free up space" lies over a folder it was opened from, header and chips too. */
    private val coveredByCleanup get() = actions.openCleanup?.showing == true

    /** The chips above the dock, over the full list of recent files and the duplicates. */
    fun showRecentChips() {
        val category = browser.folder?.category?.takeIf {
            it.recent && !views.homeShown && !views.pageShown && !actions.selection.selectionShown &&
                !coveredByCleanup
        }
        if (category != null) recentChips.show(category)
        val copies = browser.folder?.category == Category.DUPLICATES && !views.homeShown &&
            !views.pageShown && !actions.selection.selectionShown && !actions.selection.picking &&
            !coveredByCleanup
        views.showChips(category?.let { recentChips.view }
            ?: if (copies) actions.cleanup.chips else null)
    }

    fun showingResults() = search.wantsResults && SearchIndex.state != SearchIndex.State.NONE &&
        pane.made && pane.adapter.listing.isResults

    /** How many the search found, in the title's place. */
    fun showResultsHeader() {
        val count = pane.adapter.listing.list.count
        views.showHeader(true)
        views.showTools(false, null)
        views.showPath(root, null, false)
        views.title.title(
            if (count >= SEARCH_LIMIT) activity.resources.getQuantityString(R.plurals.first_matches, count, count)
            else activity.resources.getQuantityString(R.plurals.matches, count, count))
        views.line.text =
            if (Filters.sources(search.filters) == 0) activity.getString(R.string.in_all_folders) else ""
    }

    fun updateTools() {
        val shown = browser.folder?.takeIf { !search.searching }
        // A grid would lose where one set of copies ends, and there are no previews inside a ZIP.
        views.showTools(shown?.dir != null, shown?.takeIf { it.sets == null && it.archive == null }?.grid)
    }

    fun updateLine() {
        // While selecting, the line holds the selection's size.
        if (!views.headerShown || actions.selection.selecting || showingResults()) return
        actions.picker.pickLine()?.let {
            views.line.text = it
            return
        }
        val shown = browser.folder
        views.line.text = if (shown == null) "" else {
            val count = shown.list.count
            val items = activity.resources.getQuantityString(R.plurals.items, count, count)
            if (shown.openMs < 0 || !Prefs.showTime(activity)) items else activity.getString(R.string.items_and_time, items, shown.openMs)
        }
    }

    private fun nameOf(place: ByteArray): String {
        Category.at(place)?.let { return activity.getString(it.label) }
        Volumes.at(place)?.let { return it.label }
        return when {
            place.isEmpty() -> activity.getString(R.string.home)
            place.contentEquals(root) -> activity.getString(R.string.internal_storage)
            else -> String(place, Charsets.UTF_8).substringAfterLast('/')
        }
    }
}
