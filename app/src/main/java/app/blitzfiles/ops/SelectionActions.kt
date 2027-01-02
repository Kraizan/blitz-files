package app.blitzfiles.ops

import android.app.Activity
import android.os.Looper
import android.text.format.Formatter
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.FileRow
import app.blitzfiles.browse.ListPane
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.TopBar
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Priority
import app.blitzfiles.core.Turns
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.parentPath
import app.blitzfiles.design.ActionButton
import app.blitzfiles.design.ActionRow
import app.blitzfiles.design.Motion
import app.blitzfiles.design.SheetItem
import app.blitzfiles.design.TapView
import app.blitzfiles.design.onNextFrameTimed
import app.blitzfiles.external.Modes
import app.blitzfiles.favourites.favouriteItem
import app.blitzfiles.home.collectionId
import app.blitzfiles.preview.Detailed
import app.blitzfiles.preview.Details
import app.blitzfiles.search.Search
import app.blitzfiles.similar.AlikeList
import app.blitzfiles.similar.Titles

private const val SLASH = '/'.code.toByte()
/** The selection's folder adding up: far above the list's own numbers, and never cancelled. */
private const val SIZE_JOB = Int.MAX_VALUE / 2

/** Share hands every file to the other app in one message, which has a size limit. */
internal const val SHARE_LIMIT = 500

/** Selecting files, what the header and dock then show, and the actions on the selection. */
class SelectionActions(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val files: FileActions,
    private val subjects: SheetSubjects,
) {
    lateinit var actions: Actions
    lateinit var pane: ListPane
    lateinit var lister: Lister
    lateinit var browser: Browser
    lateinit var search: Search
    lateinit var topBar: TopBar

    private val selection get() = Session.selection
    private val dialogs get() = views.sheets

    val selecting get() = selection.active
    val picking get() = Session.pick != null

    private var drag: DragSelect? = null
    /**
     * The finger that started the selection is still down: nothing that would move the list
     * changes until it lifts.
     */
    private var held = false
    /** Whether the header and dock show the selection. */
    val selectionShown get() = selecting && !held
    /** A search update was held back to keep the selected results still. */
    private var searchHeld = false

    fun stop() {
        drag?.stop()
    }

    // Selection

    fun listCreated(list: RecyclerView) {
        drag = DragSelect(list, ::reach, ::released, ::markAt, ::slid, ::markTapped)
            .also { list.addOnItemTouchListener(it) }
        // So that the first selection doesn't have to make its buttons.
        Looper.myQueue().addIdleHandler {
            if (!activity.isDestroyed) buttons()
            false
        }
    }

    private fun reach(gesture: RangeGesture, position: Int) {
        val listing = pane.adapter.listing
        val added = gesture.reach(position, listing.list.count,
            keyAt = { keyOf(listing.path(it)) },
            selected = { selection.has(listing, it) },
            select = { selection.set(listing, it, true)?.let(::wantSize) },
            deselect = selection::remove)
        if (added) selectionChanged()
    }

    /** The row whose mark is at [x], [y] of the list, if it can be picked there. */
    private fun markAt(x: Float, y: Float): Int {
        if (picking) return -1
        val row = views.list.findChildViewUnder(x, y) as? FileRow ?: return -1
        if (!row.onMark(x - row.left)) return -1
        val at = views.list.getChildAdapterPosition(row)
        val listing = pane.adapter.listing
        if (at !in 0 until listing.list.count) return -1
        val choose = Modes.choose ?: return at
        val fits = choose.multiple && listing.list.type(at) != PackedList.DIRECTORY &&
            choose.fits(listing, at)
        return if (fits) at else -1
    }

    /** A finger has slid from the mark of row [at]: that row is the start of a range. */
    private fun slid(at: Int, rawX: Float, rawY: Float) {
        val listing = pane.adapter.listing
        if (at !in 0 until listing.list.count) return
        Modes.choose?.let { selection.only = it::fits }
        val first = !selecting
        held = first
        drag?.begin(keyOf(listing.path(at)), at, rawX, rawY)
        selection.set(listing, at, true)?.let(::wantSize)
        if (first) lister.dropPrefetch()
        selectionChanged()
        Motion.track("mark", Motion.MARK)
    }

    private fun markTapped(at: Int) {
        val listing = pane.adapter.listing
        if (at !in 0 until listing.list.count) return
        if (selecting) toggle(listing, at) else longPressed(listing, at, null)
    }

    /** Ends any press in progress, as when the app is left. */
    fun settle() {
        drag?.release()
    }

    private fun released() {
        if (!held) return
        held = false
        if (!selecting) return
        selectionSettled()
        selectionChanged()
    }

    fun isSelected(listing: Listing, i: Int) = selection.active && selection.has(listing, i)

    /** Where entry [i] of [pressed] is in the list now shown, or -1. */
    private fun shownPosition(pressed: Listing, i: Int): Int {
        val shown = pane.adapter.listing
        if (shown === pressed) return i
        if (Selection.scopeOf(shown) != Selection.scopeOf(pressed)) return -1
        return positionOf(keyOf(pressed.path(i)), i, shown.list.count) { keyOf(shown.path(it)) }
    }

    /** A tap on entry [i] of [pressed]. False if it should be opened. */
    fun tapped(pressed: Listing, i: Int): Boolean {
        Modes.choose?.let { choose ->
            if (pressed.list.type(i) == PackedList.DIRECTORY) return false
            if (!choose.fits(pressed, i)) choose.refuse(pressed)
            else if (!choose.multiple) choose.give(listOf(pressed.path(i)))
            // The first tick starts the selection.
            else if (!selecting) longPressed(pressed, i, null)
            else toggle(pressed, i)
            return true
        }
        if (picking) {
            if (pressed.list.type(i) == PackedList.DIRECTORY) return false
            views.say(R.string.choose_folder)
            return true
        }
        if (!selecting) return false
        toggle(pressed, i)
        return true
    }

    private fun toggle(pressed: Listing, i: Int) {
        val start = Perf.now()
        val listing = pane.adapter.listing
        val position = shownPosition(pressed, i)
        // Gone meanwhile: nothing else is toggled in its place.
        if (position < 0) return
        selection.set(listing, position, !selection.has(listing, position))?.let(::wantSize)
        selectionChanged()
        logSelect(start)
    }

    /**
     * A long press on entry [i] of [pressed], which [row] showed when it was pressed; without a
     * row, one that no finger is on the list for.
     */
    fun longPressed(pressed: Listing, i: Int, row: TapView?) {
        if (picking) return
        Modes.choose?.let { choose ->
            if (pressed.list.type(i) == PackedList.DIRECTORY || !choose.multiple) return
            if (!choose.fits(pressed, i)) return choose.refuse(pressed)
            selection.only = choose::fits
        }
        val start = Perf.now()
        val listing = pane.adapter.listing
        val position = shownPosition(pressed, i)
        if (position < 0) return
        val first = !selecting
        // Without a finger, as from TalkBack or home, there is nothing to wait for.
        val touched = row?.takeIf { it.fromTouch }
        if (touched != null) {
            held = first
            drag?.begin(keyOf(listing.path(position)), position, touched.fingerX, touched.fingerY)
        }
        selection.set(listing, position, true)?.let(::wantSize)
        if (first) lister.dropPrefetch()
        if (first && touched == null) selectionSettled()
        selectionChanged()
        Motion.track("mark", Motion.MARK)
        logSelect(start)
    }

    private fun logSelect(start: Long) {
        val count = selection.count
        val applied = Perf.now()
        views.list.onNextFrameTimed { drawStart, committedAt ->
            Perf.log("select ms=${Perf.ms(start, committedAt)} apply=${Perf.ms(start, applied)}" +
                " frame=${Perf.ms(applied, drawStart)} draw=${Perf.ms(drawStart, committedAt)}" +
                " count=$count")
        }
    }

    /** Selects every entry, or those [which] accepts. */
    fun selectAll(which: (Listing, Int) -> Boolean = { _, _ -> true }) {
        val start = Perf.now()
        val listing = pane.adapter.listing
        val first = !selecting
        val added = ArrayList<Picked>()
        for (i in 0 until listing.list.count) {
            if (which(listing, i)) selection.set(listing, i, true)?.let(added::add)
        }
        if (first && selecting) {
            lister.dropPrefetch()
            selectionSettled()
        }
        sizes(added)
        selectionChanged()
        logSelect(start)
    }

    /** Every result of a search, not only those loaded, or else says how many it was. */
    private fun selectEverything() {
        if (!pane.adapter.listing.isResults) return selectAll()
        // Not if the selection has been left while they loaded.
        val all = search.loadAll { if (selecting) selectAll() }
        if (!all) views.say(activity.resources.getQuantityString(
            R.plurals.selected_first, selection.count, selection.count))
    }

    /** Back or the X: what was started from home, and not used, ends back there. */
    fun dismiss() {
        if (!selecting) return
        drag?.stop()
        held = false
        val home = selection.dismiss()
        selectionChanged()
        if (home) browser.goHome()
    }

    fun clearSelection() {
        if (!selecting) return
        drag?.stop()
        held = false
        selection.clear()
        selectionChanged()
    }

    private fun selectionChanged() {
        if (!selecting) {
            held = false
            // Deselected by tapping: the list is then what is being looked at.
            selection.fromHome = false
        }
        // What was being renamed is no longer selected.
        if (!selecting) actions.naming.selectionGone()
        pane.redrawSelection()
        topBar.update()
        if (!selecting) {
            drag?.stop()
            views.hideSheet()
            if (searchHeld) {
                searchHeld = false
                search.rerun()
            }
        }
    }

    /** The selection has started and no finger is on the list: the keyboard can go. */
    private fun selectionSettled() {
        views.hideKeyboard()
        views.searchField.clearFocus()
    }

    /** Whether search results must stay as they are for now. */
    fun holdSearch(): Boolean {
        val hold = selecting && pane.adapter.listing.isResults
        if (hold) searchHeld = true
        return hold
    }

    private val wanted = ArrayList<Picked>()

    private fun wantSize(item: Picked) {
        wanted.add(item)
        if (wanted.size == 1) Work.main.post {
            val batch = wanted.toList()
            wanted.clear()
            sizes(batch)
        }
    }

    /** Reads the sizes of [items] from storage, which also finds those that are no longer there. */
    private fun sizes(items: List<Picked>) {
        // Inside a ZIP file the sizes are known, and storage has no such paths.
        if (items.isEmpty() || pane.adapter.listing.archive != null) return
        folderSizes(items.filter { it.folder })
        Work.stat.execute {
            val values = LongArray(items.size * 2)
            val written = NativeCore.statEntries(
                root, packList(items.map { it.path }), 0, items.size, values)
            if (written <= 0) return@execute
            Work.main.post {
                if (activity.isDestroyed) return@post
                val gone = HashSet<String>()
                for (i in 0 until written) {
                    val key = keyOf(items[i].path)
                    if (selection.get(key) !== items[i]) continue
                    // Both -1: it can't be read.
                    if (values[i * 2] < 0 && values[i * 2 + 1] < 0) gone.add(key)
                    else selection.setSize(items[i], values[i * 2])
                }
                if (gone.isNotEmpty()) vanished(gone)
                topBar.update()
            }
        }
    }

    /** Adds up what each of [folders] holds, for the total, one at a time. */
    private fun folderSizes(folders: List<Picked>) {
        if (folders.isEmpty()) return
        val hidden = pane.adapter.listing.flags and NativeCore.FLAG_SHOW_HIDDEN != 0
        Work.sizes.execute {
            for (item in folders) {
                var end = item.path.size - 1
                while (end > 0 && item.path[end] != SLASH) end--
                if (end <= 0) continue
                val listing = packList(listOf(item.path.copyOfRange(end + 1, item.path.size)),
                    byteArrayOf(PackedList.DIRECTORY.toByte()))
                val out = LongArray(1)
                // Dropped since it was asked for: nothing is read.
                if (!Turns.take(Priority.FOLDER_SIZES) {
                        NativeCore.folderSizes(item.path.copyOf(end), listing, hidden, SIZE_JOB, out) == 0
                    }.let { it == true }) continue
                Work.main.post {
                    if (activity.isDestroyed) return@post
                    selection.setFolderSize(item, out[0])
                    topBar.update()
                }
            }
        }
    }

    private fun vanished(keys: Set<String>) {
        keys.forEach(selection::remove)
        sayGone(keys.size)
        browser.dropFromList(keys)
        selectionChanged()
    }

    fun sayGone(count: Int) {
        val message = activity.resources.getQuantityString(R.plurals.selection_gone, count, count)
        // TalkBack reads a toast out.
        views.say(message)
    }

    /** [listing] is about to be shown, perhaps in place of one with a selection. */
    fun showing(listing: Listing) {
        if (!selecting) return
        drag?.stop()
        // Nothing stays selected that isn't on the list being shown.
        if (selection.scope != Selection.scopeOf(listing)) {
            selection.clear()
        } else {
            val gone = selection.prune(listing)
            if (gone == 0) return
            sayGone(gone)
        }
        // After the new list is in place.
        Work.main.post { if (!activity.isDestroyed) selectionChanged() }
    }

    /**
     * Another app may have deleted something while this one was away. A folder's listing is
     * looked at again anyway, which prunes its selection; a ZIP file's is read here.
     */
    fun resumed() {
        if (!selecting) return
        val listing = pane.adapter.listing
        if (listing.dir == null) sizes(selection.all())
        else if (listing.archive != null) browser.reload()
    }

    // Header and dock

    /** True if the header shows the selection. */
    fun header(): Boolean {
        views.showSelectionHeader(selectionShown, ::dismiss)
        if (!selectionShown) return false
        views.showHeader(true)
        views.showTools(false, null)
        views.title.text = activity.resources.getQuantityString(
            R.plurals.selected, selection.count, selection.count)
        // The running total: files, and the folders added up so far.
        val size = Formatter.formatShortFileSize(activity, selection.bytes + selection.folderBytes)
        val pending = selection.unsized > 0 || selection.sizedFolders < selection.folders &&
            pane.adapter.listing.archive == null
        val slides = !picking && !pane.adapter.listing.grid && Modes.choose?.multiple != false
        views.line.text = when {
            pending && selection.bytes + selection.folderBytes == 0L -> activity.getString(R.string.sizing)
            pending -> activity.getString(R.string.size_so_far, size)
            selection.folders == 0 ->
                if (slides) activity.getString(R.string.size_slide, size) else size
            else -> {
                val folders = activity.resources.getQuantityString(
                    R.plurals.folder_count, selection.folders, selection.folders)
                val files = selection.count - selection.folders
                if (files == 0) activity.getString(R.string.folders_size, folders, size)
                else activity.getString(R.string.folders_files_size, folders,
                    activity.resources.getQuantityString(R.plurals.files, files, files), size)
            }
        }
        return true
    }

    private var actionBar: ActionRow? = null
    private var shareAction: ActionButton? = null

    /** The dock's actions on the selection. */
    fun bar(): View = Modes.choose?.bar(selection::all)
        ?: if (pane.adapter.listing.archive != null) actions.archive.bar()
        else buttons().also { shareAction?.dimmed = selection.folders > 0 }

    private fun buttons(): View = actionBar ?: ActionRow(activity).also { bar ->
        fun add(@DrawableRes icon: Int, @StringRes label: Int, action: () -> Unit) =
            ActionButton(activity, icon, activity.getString(label)) {
                if (selecting && !dialogs.showing) {
                    // What More offers is not yet an action.
                    if (label != R.string.more) selection.fromHome = false
                    action()
                }
            }.also(bar::addView)
        add(R.drawable.ic_copy, R.string.copy) { actions.picker.start(OpKind.COPY) }
        add(R.drawable.ic_move, R.string.move) { actions.picker.start(OpKind.MOVE) }
        shareAction = add(R.drawable.ic_share, R.string.share) { share() }
        add(R.drawable.ic_delete, R.string.delete, ::delete)
        add(R.drawable.ic_more, R.string.more, ::more)
        actionBar = bar
    }

    private fun more() {
        fun item(@StringRes label: Int, @DrawableRes icon: Int, action: () -> Unit) =
            views.sheetItem(label, icon) {
                if (label != R.string.clear_selection) selection.fromHome = false
                action()
            }
        val items = ArrayList<SheetItem>()
        val one = selection.count == 1
        if (one) items += item(R.string.rename, R.drawable.ic_rename) { actions.naming.rename() }
        // In results, Recent, a category or a list of "Free up space", the folder is elsewhere.
        if (one && pane.adapter.listing.dir == null) {
            val path = selection.all().single().path
            items += item(R.string.show_in_folder, R.drawable.ic_new_folder) {
                browser.showInFolder(path)
            }
        }
        val only = if (one) selection.all().single() else null
        if (only != null && !only.folder && pane.adapter.listing.archive == null &&
            AlikeList.offered(activity, only.path)) {
            items += item(R.string.more_like_this, R.drawable.ic_search) {
                browser.showAlike(only.path)
            }
        }
        val within = pane.adapter.listing.collection
        if (within != null) {
            items += item(R.string.remove_from_collection, R.drawable.ic_close) {
                val paths = selection.all().map { it.path }
                clearSelection()
                browser.home.collections.removeFrom(collectionId(within), paths)
            }
        }
        items += item(R.string.select_all, R.drawable.ic_select_all, ::selectEverything)
        items += favouriteItem(activity, selection.all(), ::item, ::clearSelection) { text, undo ->
            views.notes.say(text, action = undo)
        }
        // Inside a ZIP file there is no file to keep a path of.
        if (pane.adapter.listing.archive == null && !Modes.active) {
            items += item(R.string.add_to_collection, R.drawable.ic_collection) {
                val picked = selection.all()
                browser.home.collections.offer(picked.map { it.path },
                    suggested = Titles.nameFor(picked.map { it.path }),
                    folders = picked.filter { it.folder }.mapTo(HashSet()) { keyOf(it.path) },
                    done = ::clearSelection)
            }
        }
        if (!one) {
            items += item(R.string.clear_selection, R.drawable.ic_clear_selection, ::dismiss)
        }
        items += actions.archive.moreItems(selection.all())
        items += item(R.string.details, R.drawable.ic_info) { details() }
        views.showMenu(R.string.more, subjects.about(selection.all()), items)
    }

    private fun share() {
        val items = selection.all()
        when {
            items.any { it.folder } -> views.say(R.string.no_folder_share)
            items.size > SHARE_LIMIT -> views.say(activity.getString(R.string.share_limit, SHARE_LIMIT))
            else -> files.share(items.map { it.path })
        }
    }

    private fun details() {
        val items = selection.all().map { Detailed(it.path, it.folder, if (it.folder) -1 else it.size) }
        val shown = pane.adapter.listing
        val folder = shown.dir
        val inFolder = folder != null && items.all { parentPath(it.path).contentEquals(folder) }
        val one = items.singleOrNull()?.takeIf { !it.folder && shown.archive == null }
        // Looked up first, so that nothing in the sheet moves.
        Titles.ask(activity, root, one?.path) { title ->
            if (activity.isDestroyed || !selecting || views.sheetShown) return@ask
            val offered = one != null && AlikeList.offered(activity, one.path)
            val like: ((ByteArray) -> Unit)? =
                { path: ByteArray -> browser.showAlike(path, dialogs::dismiss) }.takeIf { offered }
            val details = Details(activity, root, files, browser::openFolder, { views.notes.say(it) },
                items, inFolder, dialogs::dismiss, browser::showInFolder, title, like)
            dialogs.custom(activity.getString(R.string.details), details.view, details::stop)
        }
    }

    private fun delete() {
        val items = selection.all()
        val asked = actions.openCleanup?.confirmDelete(
            items.map { it.path }, pane.adapter.listing) { going ->
            // Not if the selection has changed while storage was looked at.
            if (selection.count == items.size && items.all { selection.get(keyOf(it.path)) === it }) {
                val keys = going.mapTo(HashSet(), ::keyOf)
                trash(items.filter { keyOf(it.path) in keys })
            }
        }
        if (asked != true) trash(items)
    }

    private fun trash(items: List<Picked>) {
        val plan = Plan(OpKind.TRASH, items.map { it.path }, items.map { nameIn(it.path) },
            items.map { it.folder })
        // Cleared only once it has started, so that a refusal keeps the selection.
        if (actions.results.run(plan)) clearSelection()
    }
}
