package app.blitzfiles.browse

import app.blitzfiles.core.Volumes
import android.app.Activity
import app.blitzfiles.R
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.design.title
import app.blitzfiles.groups.Groups
import app.blitzfiles.home.Category
import app.blitzfiles.home.groupKey
import app.blitzfiles.ops.Actions
import app.blitzfiles.search.matchCount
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
        if (search.searching) views.showChips(if (actions.selection.selectionShown) null else search.row)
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
        val inSets = browser.folder?.category?.takeIf {
            it == Category.DUPLICATES || it == Category.SIMILAR_PHOTOS
        }
        val copies = inSets != null && !views.homeShown &&
            !views.pageShown && !actions.selection.selectionShown && !actions.selection.picking &&
            !coveredByCleanup
        views.showChips(category?.let { recentChips.view }
            ?: if (copies) actions.cleanup.chips(inSets!!) else null)
    }

    fun showingResults() = search.wantsResults && SearchIndex.state != SearchIndex.State.NONE &&
        pane.made && pane.adapter.listing.isResults

    /** How many the search found, in the title's place. */
    fun showResultsHeader() {
        val listing = pane.adapter.listing
        val (count, first) = matchCount(listing.list.count, search.total, listing.more)
        views.showHeader(true)
        views.showTools(false, null)
        views.showPath(root, null, false)
        views.title.title(activity.resources.getQuantityString(
            if (first) R.plurals.first_matches else R.plurals.matches, count, count))
        views.line.text =
            if (search.filters.placed) "" else activity.getString(R.string.in_all_folders)
    }

    fun updateTools() {
        val shown = browser.folder?.takeIf { !search.searching }
        // A grid would lose where one set of copies ends, and there are no previews inside a ZIP.
        views.showTools(shown?.dir != null || shown?.category?.sortable == true, shown?.takeIf { it.sets == null && it.archive == null }?.grid)
    }

    fun updateLine() {
        // While selecting, the line holds the selection's size.
        if (!views.headerShown || actions.selection.selecting || showingResults()) return
        actions.picker.pickLine()?.let {
            views.line.text = it
            return
        }
        val shown = browser.folder
        if (shown?.category == Category.SIMILAR_PHOTOS) {
            actions.openCleanup?.comparing()?.let {
                views.line.text = it
                return
            }
        }
        views.line.text = if (shown == null) "" else {
            val count = shown.list.count
            val items = activity.resources.getQuantityString(R.plurals.items, count, count)
            if (shown.openMs < 0 || !Prefs.showTime(activity)) items else activity.getString(R.string.items_and_time, items, shown.openMs)
        }
    }

    private fun nameOf(place: ByteArray): String {
        if (Category.at(place) == Category.GROUP) {
            return Groups.known(groupKey(place))?.name ?: activity.getString(R.string.group)
        }
        Category.at(place)?.let { return activity.getString(it.label) }
        Volumes.at(place)?.let { return it.label }
        return when {
            place.isEmpty() -> activity.getString(R.string.home)
            place.contentEquals(root) -> activity.getString(R.string.internal_storage)
            else -> String(place, Charsets.UTF_8).substringAfterLast('/')
        }
    }
}
