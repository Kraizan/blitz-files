package app.blitzfiles.browse

import android.app.Activity
import app.blitzfiles.R
import app.blitzfiles.core.Order
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SORT_DATE
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.design.Group
import app.blitzfiles.design.SheetItem
import app.blitzfiles.home.HomeScreen
import app.blitzfiles.home.HomeStore
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Session
import app.blitzfiles.search.Search

/** The lines of the font's licence that head a section. */
private val LICENCE_HEADINGS = setOf(
    "PREAMBLE", "DEFINITIONS", "PERMISSION & CONDITIONS", "TERMINATION", "DISCLAIMER")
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
        if (!views.pageShown && !Session.binOpen && Session.pick == null && browser.destination() != null) {
            items += item(R.string.new_folder, R.drawable.ic_new_folder) { actions.naming.newFolder() }
        }
        if (!views.pageShown && !search.searching && Session.pick == null && browser.folder?.archive != null &&
            !views.homeShown) items += actions.archive.menuItems()
        items += item(R.string.show_hidden, R.drawable.ic_eye, Prefs.hidden(activity)) {
            toggleHidden()
            if (views.pageShown) showSettings()
        }
        if (!views.pageShown && !Session.binOpen && Session.pick == null) {
            items += item(R.string.free_up_space, R.drawable.ic_storage) {
                if (search.searching) search.close(restoreFolder = true)
                actions.cleanup.open()
            }
        }
        if (!views.pageShown) {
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
    }

    /** Picks up a settings page that was open when the activity was recreated. */
    fun reopenSettings() = openSettings()

    /** Draws the settings page, or redraws it after a change. */
    private fun showSettings() {
        fun toggle(label: Int, on: Boolean, change: () -> Unit) =
            SheetItem(activity.getString(label), on, single = false) {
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
        val order = Prefs.defaultOrder(activity)
        fun choose(next: Order) {
            Prefs.setDefaultOrder(activity, next)
            // Positions saved in the old order mean nothing in the new one.
            browser.forgetScrolls()
            showSettings()
        }
        val items = listOf(
            toggle(R.string.show_hidden, Prefs.hidden(activity)) { toggleHidden() },
            toggle(R.string.show_time, Prefs.showTime(activity)) {
                Prefs.setShowTime(activity, !Prefs.showTime(activity))
            },
            toggle(R.string.open_in_blitz, Prefs.openInBlitz(activity)) {
                Prefs.setOpenInBlitz(activity, !Prefs.openInBlitz(activity))
            },
            SheetItem(activity.getString(R.string.licences)) { showLicences() })
        views.showPage(R.string.settings, items, listOf(
            Group(activity.getString(R.string.theme), themes),
            Group(activity.getString(R.string.default_sort), sortItems(order, ::choose)),
            Group(activity.getString(R.string.order), orderItems(order, ::choose))))
    }

    private fun showLicences() {
        val text = activity.resources.openRawResource(R.raw.ofl_dela).bufferedReader().use { it.readText() }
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
        val dir = shown.dir ?: return
        fun choose(order: Order) {
            views.hideSheet()
            Prefs.setOrder(activity, dir, order)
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
                    listOf(view(R.string.view_list, false), view(R.string.view_grid, true)))))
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
                choose(Order(order.by, descending))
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
