package app.blitzfiles.ops

import android.app.Activity
import android.view.View
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Work
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.parentPath
import app.blitzfiles.design.ActionButton
import app.blitzfiles.design.ActionRow
import app.blitzfiles.design.Choice
import app.blitzfiles.preview.Binned
import app.blitzfiles.preview.Detailed
import app.blitzfiles.preview.Details
import app.blitzfiles.similar.Titles

/** The recycle bin: its screen, what is done with what is chosen there, and undoing a move to it. */
class BinActions(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val files: FileActions,
    private val clashes: Clashes,
    private val subjects: SheetSubjects,
) {
    lateinit var actions: Actions
    lateinit var browser: Browser

    private val dialogs get() = views.sheets

    /** Something is being looked up before it is asked about or shown. */
    private var preparing = false

    private var bin: BinScreen? = null
    private var binBar: LinearLayout? = null

    val inBin get() = Session.binOpen && Session.pick == null

    /** Nothing is chosen there, so there is nothing to do. */
    val idle get() = bin?.items.isNullOrEmpty() || Session.binSelected.isEmpty()

    private fun binScreen(): BinScreen = bin ?: BinScreen(
        activity, root, Session.binSelected,
        onSelectionChanged = actions::renderDock,
        onRestore = { restore(it) },
        onDelete = ::confirmDelete,
        onEmpty = ::confirmDelete,
        onLeftovers = { paths ->
            actions.results.run(Plan(OpKind.TRASH, paths, paths.map(::nameIn), paths.map { false }))
        },
    ).also { bin = it }

    fun view() = binScreen().view

    /** Lists the bin again, if it has been looked at. */
    fun refresh() {
        bin?.load()
    }

    fun openBin() {
        if (Session.pick != null) return
        Session.binOpen = true
        Session.binSelected.clear()
        // What was true when last looked at waits for the new listing.
        bin?.opening()
        actions.render()
        binScreen().load()
    }

    /** Back in the recycle bin: drops its selection first, then leaves. */
    fun backInBin() {
        if (Session.binSelected.isNotEmpty()) {
            Session.binSelected.clear()
            bin?.changed()
        } else {
            leave()
        }
    }

    /** The bin and its selection go, so that only what is opened next shows. */
    fun leave() {
        if (!Session.leaveBin()) return
        if (views.pageShown) views.hidePage()
        bin?.changed()
        actions.render()
    }

    /** The activity was recreated with the recycle bin open. */
    fun reopenBin() {
        if (Session.binOpen) binScreen().load()
    }

    fun bar(): View = binBar ?: LinearLayout(activity).also { bar ->
        bar.gravity = android.view.Gravity.CENTER_VERTICAL
        val row = ActionRow(activity)
        bar.addView(row, LinearLayout.LayoutParams(0, -2, 1f))
        fun add(@DrawableRes icon: Int, @StringRes label: Int, action: (List<TrashItem>) -> Unit) =
            ActionButton(activity, icon, activity.getString(label)) {
                val chosen = bin?.chosen().orEmpty()
                if (chosen.isEmpty()) views.say(R.string.nothing_selected)
                else if (!dialogs.showing) action(chosen)
            }.also(row::addView)
        listOf(
            add(R.drawable.ic_move, R.string.restore) { restore(it) },
            add(R.drawable.ic_delete, R.string.delete_forever) { confirmDelete(it) },
            add(R.drawable.ic_info, R.string.details, ::binDetails))
        binBar = bar
    }

    private fun confirmDelete(items: List<TrashItem>) {
        if (items.isEmpty() || dialogs.showing) return
        // Fixed now: the button names exactly these.
        val folders = items.map { it.kind == TrashKind.FOLDER }
        val plan = Plan(OpKind.DELETE, items.map { it.id }, items.map { it.name() }, folders)
        val what = activity.resources.counted(folders)
        dialogs.ask(
            activity.getString(R.string.delete_title, what),
            subjects.aboutBin(items), activity.getString(R.string.delete_forever_message),
            Choice(activity.getString(R.string.delete_forever), danger = true) {
                if (actions.results.run(plan)) Session.binSelected.clear()
            })
    }

    private fun restore(items: List<TrashItem>) = restore(items, warned = false)

    /** [warned]: the user knows that some files of the incomplete items are gone. */
    private fun restore(items: List<TrashItem>, warned: Boolean) {
        if (items.isEmpty() || dialogs.showing || preparing) return
        val incomplete = items.count { it.incomplete }
        if (incomplete > 0 && !warned) {
            dialogs.ask(activity.getString(R.string.partly_deleted), subjects.aboutBin(items),
                activity.resources.getQuantityString(R.plurals.restore_incomplete, incomplete, incomplete),
                Choice(activity.getString(R.string.restore_what_is_left)) {
                    restore(items, warned = true)
                })
            return
        }
        val ids = items.map { it.id }
        val names = items.map { it.name() }
        val folders = items.map { it.kind == TrashKind.FOLDER }
        val places = items.map { it.originalPath }
        val lost = places.count { it == null }
        if (lost > 0) {
            dialogs.ask(activity.getString(R.string.restore), subjects.aboutBin(items),
                activity.resources.getQuantityString(R.plurals.no_record_restore, lost, lost),
                Choice(activity.getString(R.string.choose_a_folder)) {
                    Session.pick = Pick(OpKind.RESTORE, ids, names, folders, places, items.map { it.storedAt })
                    Session.binSelected.clear()
                    browser.beginPick()
                    actions.render()
                })
            return
        }
        preparing = true
        Work.stat.execute {
            val found = clashes.restoreClashes(places, names, null)
            val there = if (found.any(clashes::isFolder)) There.FOLDER else There.FILES
            val existing = found.singleOrNull()?.let(clashes::describeExisting)
            // Named only if all of them are in the one folder.
            val folder = found.map { String(parentPath(it), Charsets.UTF_8) }.distinct()
                .singleOrNull()?.let { clashes.folderName(it.toByteArray()) }
            Work.main.post {
                preparing = false
                if (activity.isDestroyed || !inBin) return@post
                clashes.ask(found.size, subjects.aboutBin(items), existing, folder, there) {
                    if (actions.results.run(Plan(OpKind.RESTORE, ids, names, folders, conflict = it))) {
                        Session.binSelected.clear()
                    }
                }
            }
        }
    }

    private fun binDetails(items: List<TrashItem>) {
        if (dialogs.showing || preparing) return
        preparing = true
        Work.stat.execute {
            // Gone to only if the folder it came from is still there.
            val from = items.singleOrNull()?.originalPath?.let(::parentPath)
            val there = from != null &&
                PackedList(NativeCore.listDir(from, NativeCore.FLAG_SHOW_HIDDEN)).error == 0
            val one = items.singleOrNull()?.takeIf { it.kind != TrashKind.FOLDER }
            val was = one?.originalPath
            val title = if (one == null || was == null) null else Titles.find(
                activity.applicationContext, root, listOf(was), listOf(one.storedAt))[0]?.text
            Work.main.post {
                preparing = false
                if (activity.isDestroyed || !inBin) return@post
                val detailed = items.map {
                    Detailed(it.storedAt, it.kind == TrashKind.FOLDER, -1, it.originalPath, there,
                        Binned(it.deletedAt) { restore(listOf(it)) })
                }
                val details = Details(activity, root, files, browser::openFolder, views::say, detailed, false, dialogs::dismiss, title = title)
                dialogs.custom(activity.getString(R.string.details), details.view, details::stop)
            }
        }
    }
}
