package app.blitzfiles.browse

import app.blitzfiles.core.Volumes
import android.app.Activity
import app.blitzfiles.R
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.design.chipOverDock
import app.blitzfiles.design.filterChip
import app.blitzfiles.design.title
import app.blitzfiles.collections.Collections
import app.blitzfiles.home.Category
import app.blitzfiles.home.collectionId
import app.blitzfiles.home.isCollectionsScreen
import app.blitzfiles.ops.Actions
import app.blitzfiles.search.matchCount
import app.blitzfiles.search.Search
import app.blitzfiles.similar.AlikeList
import app.blitzfiles.similar.Titles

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

    /** Over "More like this": puts all of the list in a collection. */
    private val collect by lazy {
        chipOverDock(filterChip(activity, role = null) {
            val listing = browser.folder?.takeIf { it.alike != null } ?: return@filterChip
            val paths = List(listing.list.count, listing::path)
            browser.home.collections.offer(paths, suggested = Titles.nameFor(paths))
        }.apply { setText(R.string.add_all_to_collection) })
    }

    fun update() {
        if (search.searching) views.showChips(if (actions.selection.selectionShown) null else search.row)
        else showRecentChips()
        if (actions.selection.header()) {
            actions.render()
            return
        }
        // The screen of collections has a header of its own.
        if (browser.showingCollections || actions.review?.showing == true) {
            views.showHeader(false)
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
                views.showPath(root, place.takeIf { Category.at(it) == null && AlikeList.pathOf(it) == null },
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
        // Not for a file with nothing like it.
        val alike = browser.folder?.takeIf {
            it.alike != null && it.list.count > 1 && !views.homeShown && !views.pageShown &&
                !actions.selection.selectionShown && !actions.selection.picking
        }
        views.showChips(if (alike != null) collect else category?.let { recentChips.view }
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
        views.showTools(shown?.dir != null || shown?.category?.sortable == true, shown?.takeIf { it.sets == null && it.archive == null && it.alike == null }?.grid)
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
        if (Category.at(place) == Category.COLLECTION && !isCollectionsScreen(place)) {
            return Collections.brief(collectionId(place))?.name
                ?: activity.getString(R.string.collection)
        }
        Category.at(place)?.let { return activity.getString(it.label) }
        if (AlikeList.pathOf(place) != null) return activity.getString(R.string.more_like_this)
        Volumes.at(place)?.let { return it.label }
        return when {
            place.isEmpty() -> activity.getString(R.string.home)
            place.contentEquals(root) -> activity.getString(R.string.internal_storage)
            else -> String(place, Charsets.UTF_8).substringAfterLast('/')
        }
    }
}
