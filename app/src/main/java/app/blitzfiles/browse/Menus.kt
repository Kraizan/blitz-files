package app.blitzfiles.browse

import android.app.Activity
import app.blitzfiles.R
import app.blitzfiles.core.Order
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SORT_DATE
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.design.Group
import app.blitzfiles.documents.Documents
import app.blitzfiles.documents.Indexer
import app.blitzfiles.groups.Groups
import app.blitzfiles.home.Category
import app.blitzfiles.home.groupKey
import app.blitzfiles.design.SheetItem
import app.blitzfiles.external.Modes
import app.blitzfiles.home.HomeScreen
import app.blitzfiles.home.HomeStore
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Session
import app.blitzfiles.search.Search

/** The lines of the font's licence that head a section. */
private val LICENCE_HEADINGS = setOf(
    "PREAMBLE", "DEFINITIONS", "PERMISSION & CONDITIONS", "TERMINATION", "DISCLAIMER",
    "RAR AND 7Z READERS", "MIT LICENSE", "APACHE LICENSE 2.0")
private const val LICENCE_NAME = "SIL OPEN FONT LICENSE Version"

/** The menu, the sheet that sorts a folder, and the settings page with what it opens. */
class Menus(
    private val activity: Activity,
    private val views: BrowserViews,
    private val browser: Browser,
    private val lister: Lister,
    private val home: HomeScreen,
    private val search: Search,
    private val actions: Actions,
    private val topBar: TopBar,
) {
    fun showMenu() {
        views.hideKeyboard()
        fun item(label: Int, icon: Int, checked: Boolean? = null, action: () -> Unit) =
            SheetItem(activity.getString(label), checked, single = false, icon = icon) {
                views.hideSheet()
                action()
            }
        val items = ArrayList<SheetItem>()
        // Only where a folder can be made, and not where the screen already offers it.
        if (!views.pageShown && !Session.binOpen && Session.pick == null && Modes.choose == null &&
            browser.destination() != null) {
            items += item(R.string.new_folder, R.drawable.ic_new_folder) { actions.naming.newFolder() }
        }
        if (!views.pageShown && !search.searching && Session.pick == null && Modes.choose == null &&
            browser.folder?.archive != null &&
            !views.homeShown) items += actions.archive.menuItems()
        val group = browser.folder?.takeIf {
            it.category == Category.GROUP && !views.homeShown && !views.pageShown &&
                !search.searching && !Session.binOpen
        }?.group
        if (group != null) {
            val key = groupKey(group)
            Groups.known(key)?.let { items += home.groupActions.items(key, it.name, saved = false) }
        }
        if (search.searching && !views.pageShown && !Modes.active) {
            search.asGroup()?.let { (query, filters) ->
                items += item(R.string.save_as_group, R.drawable.ic_search) {
                    home.groupActions.save(query, filters)
                }
            }
        }
        items += item(R.string.show_hidden, R.drawable.ic_eye, Prefs.hidden(activity)) {
            toggleHidden()
            if (views.pageShown) showSettings()
        }
        // Home has it among its places.
        if (!views.pageShown && !Session.binOpen && Session.pick == null && !Modes.active &&
            !(views.homeShown && !search.searching)) {
            items += item(R.string.free_up_space, R.drawable.ic_free_up) {
                if (search.searching) search.close(restoreFolder = true)
                actions.cleanup.open()
            }
        }
        if (!views.pageShown && !Modes.active) {
            items += item(R.string.settings, R.drawable.ic_settings) { openSettings() }
        }
        views.showMenu(R.string.menu, null, items)
    }

    private fun openSettings() {
        lister.dropPrefetch()
        views.hideSheet()
        if (search.searching) search.close(restoreFolder = true)
        showSettings()
        topBar.update()
        countPdfs()
    }

    /** Picks up a settings page that was open when the activity was recreated. */
    fun reopenSettings() = openSettings()

    /** Draws the settings page, or redraws it after a change. */
    private fun showSettings() {
        val order = Prefs.defaultOrder(activity)
        fun choose(next: Order) {
            Prefs.setDefaultOrder(activity, next)
            // Positions saved in the old order mean nothing in the new one.
            browser.forgetScrolls()
            showSettings()
        }
        fun toggle(label: Int, on: Boolean, detail: String? = null, change: () -> Unit) =
            SheetItem(activity.getString(label), on, single = false, detail = detail) {
                change()
                showSettings()
            }
        val theme = Prefs.theme(activity)
        val themes = listOf(R.string.theme_system, R.string.theme_light, R.string.theme_dark)
            .mapIndexed { choice, label ->
                SheetItem(activity.getString(label), checked = theme == choice) {
                    Prefs.setTheme(activity, choice)
                    showSettings()
                }
            }
        val items = listOfNotNull(
            toggle(R.string.show_hidden, Prefs.hidden(activity)) { toggleHidden() },
            toggle(R.string.show_time, Prefs.showTime(activity)) {
                Prefs.setShowTime(activity, !Prefs.showTime(activity))
            },
            toggle(R.string.open_in_blitz, Prefs.openInBlitz(activity)) {
                Prefs.setOpenInBlitz(activity, !Prefs.openInBlitz(activity))
            },
            toggle(R.string.folders_first, order.foldersFirst) {
                choose(order.copy(foldersFirst = !order.foldersFirst))
            },
            if (!Documents.available) null else toggle(R.string.search_in_pdfs,
                Prefs.searchInPdfs(activity), pdfLine()) {
                Prefs.setSearchInPdfs(activity, !Prefs.searchInPdfs(activity))
                progress = null
                Indexer.settingChanged(activity) { countPdfs(again = true) }
            },
            if (!anyHidden) null else SheetItem(activity.getString(R.string.hidden_groups)) {
                home.groupActions.showHidden { countPdfs(again = true) }
            },
            SheetItem(activity.getString(R.string.licences)) { showLicences() })
        views.showPage(R.string.settings, items, listOf(
            Group(activity.getString(R.string.theme), themes),
            Group(activity.getString(R.string.default_sort), sortItems(order, ::choose)),
            Group(activity.getString(R.string.order), orderItems(order, ::choose))))
    }

    /** What the settings page says of the PDFs, once counted. */
    private var progress: Documents.Progress? = null
    private var anyHidden = false

    private fun pdfLine(): String {
        val private = activity.getString(R.string.pdfs_private)
        val read = progress
        if (read == null || !Prefs.searchInPdfs(activity)) return private
        if (read.pending > 0) {
            return activity.getString(R.string.pdfs_reading, read.pdfs - read.pending, read.pdfs) +
                "\n" + private
        }
        fun count(id: Int, n: Int) = activity.resources.getQuantityString(id, n, n)
        val other = read.pdfs - read.ready
        return count(R.plurals.pdfs_searchable, read.ready) +
            (if (other > 0) " " + count(R.plurals.pdfs_unreadable, other) else "") + "\n" + private
    }

    /** Counts what the page shows, off the main thread, and draws it again. */
    private fun countPdfs(again: Boolean = false) {
        val app = activity.applicationContext
        if (again) anyHidden = false
        Indexer.background({
            Documents.progress(app) to Groups.all(app).any { it.hidden }
        }) { (read, hidden) ->
            if (activity.isDestroyed || !views.pageShown) return@background
            progress = read
            anyHidden = hidden
            showSettings()
        }
    }

    private fun showLicences() {
        val text = listOf(R.raw.ofl_dela, R.raw.notices_archive).joinToString("\n\n") { id ->
            activity.resources.openRawResource(id).bufferedReader().use { it.readText() }
        }
        // The file is wrapped and ruled: its headings and paragraphs are what to keep.
        val lines = ArrayList<String>()
        val headings = HashSet<String>()
        val paragraph = StringBuilder()
        fun end() {
            if (paragraph.isNotEmpty()) lines.add(paragraph.toString())
            paragraph.clear()
        }
        for (raw in text.lines()) {
            val line = raw.trim()
            val heading = line in LICENCE_HEADINGS || line.startsWith(LICENCE_NAME)
            if (heading || line.isEmpty() || line.all { it == '-' }) {
                end()
                if (heading) {
                    lines.add(line)
                    headings.add(line)
                }
                continue
            }
            if (paragraph.isNotEmpty()) paragraph.append(' ')
            paragraph.append(line)
        }
        end()
        views.sheets.list(activity.getString(R.string.licences),
            listOf(activity.getString(R.string.font_licence)) + lines, headings = headings)
    }

    fun closeSettings() {
        views.hidePage()
        topBar.update()
        val shown = browser.folder ?: return
        val dir = shown.dir ?: return
        // The default sort may have changed under a folder that follows it.
        if (Prefs.order(activity, dir) != shown.order) browser.rearrange(Perf.now())
    }

    /** How the folder on screen is sorted and shown. */
    fun showSort() {
        val shown = browser.folder ?: return
        val place = shown.place ?: return
        if (shown.dir == null && shown.category?.sortable != true) return
        fun choose(order: Order) {
            views.hideSheet()
            Prefs.setOrder(activity, place, order)
            browser.rearrange(Perf.now())
        }
        val order = shown.order
        val sorts = sortItems(order, ::choose)
        val ways = orderItems(order, ::choose)
        fun view(label: Int, grid: Boolean) = SheetItem(activity.getString(label), shown.grid == grid) {
            views.hideSheet()
            browser.setGrid(grid)
        }
        val count = shown.list.count
        views.sheets.choices(activity.getString(R.string.sort_and_view),
            listOf(views.titleText(), activity.resources.getQuantityString(R.plurals.items, count, count))
                .joinToString(" \u00b7 "),
            listOf(Group(activity.getString(R.string.sort_by), sorts), Group(activity.getString(R.string.order), ways),
                Group(activity.getString(R.string.view),
                    listOf(view(R.string.view_list, false), view(R.string.view_grid, true)))),
            // A category has no folders.
            if (shown.dir == null) emptyList() else listOf(SheetItem(
                activity.getString(R.string.folders_first), order.foldersFirst, single = false) {
                choose(order.copy(foldersFirst = !order.foldersFirst))
            }))
    }

    private fun sortItems(order: Order, choose: (Order) -> Unit): List<SheetItem> =
        listOf(R.string.sort_name, R.string.sort_date, R.string.sort_size, R.string.sort_type)
            .mapIndexed { by, label ->
                val on = order.by == by
                val direction = when (by) {
                    SORT_DATE -> if (order.descending) R.string.newest_first else R.string.oldest_first
                    SORT_SIZE -> if (order.descending) R.string.largest_first else R.string.smallest_first
                    else -> if (order.descending) R.string.z_to_a else R.string.a_to_z
                }
                SheetItem(activity.getString(label), checked = on,
                    detail = if (on) activity.getString(direction) else null) { choose(order.choose(by)) }
            }

    /** Which way [order] runs, the way it first comes at the start. */
    private fun orderItems(order: Order, choose: (Order) -> Unit): List<SheetItem> {
        val down = order.by == SORT_DATE || order.by == SORT_SIZE
        return when (order.by) {
            SORT_DATE -> listOf(R.string.newest_first, R.string.oldest_first)
            SORT_SIZE -> listOf(R.string.largest_first, R.string.smallest_first)
            else -> listOf(R.string.a_to_z, R.string.z_to_a)
        }.mapIndexed { i, label ->
            val descending = if (i == 0) down else !down
            SheetItem(activity.getString(label), checked = order.descending == descending) {
                choose(order.copy(descending = descending))
            }
        }
    }

    private fun toggleHidden() {
        Prefs.setHidden(activity, !Prefs.hidden(activity))
        lister.dropPrefetch()
        HomeStore.invalidate()
        home.refresh()
        browser.reload()
    }
}
