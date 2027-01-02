package app.blitzfiles.collections

import android.app.Activity
import android.content.Context
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.DOT
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Work
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.About
import app.blitzfiles.design.Choice
import app.blitzfiles.design.MessageAction
import app.blitzfiles.design.SheetItem
import app.blitzfiles.home.collectionPlace
import app.blitzfiles.ops.FileActions
import app.blitzfiles.ops.OpKind
import app.blitzfiles.ops.Outcome
import app.blitzfiles.ops.Plan
import app.blitzfiles.ops.SHARE_LIMIT
import app.blitzfiles.ops.counted
import app.blitzfiles.search.savedMatches
import java.util.UUID

/** A collection that the sheet offers to add to. */
private class Offered(val id: String, val name: String, val count: Int, val hasAll: Boolean)

/** What adding did: [paths] weren't in it before. */
private class Added(val id: String, val name: String, val paths: List<ByteArray>, val created: Boolean)

/**
 * What the user can do with collections: each is kept off the main thread, said in a message,
 * and can be undone where something is taken away. Main thread.
 */
class CollectionActions(
    private val activity: Activity,
    private val views: BrowserViews,
    private val files: FileActions,
    private val browser: Browser,
) {
    /** Told once a change has been kept. */
    var onChanged: () -> Unit = {}

    private fun <T> work(job: (Context) -> T, then: (T) -> Unit) {
        val app = activity.applicationContext
        Work.collections.execute {
            val made = job(app)
            Work.main.post { if (!activity.isDestroyed) then(made) }
        }
    }

    private fun <T> change(edit: (CollectionList) -> T, then: (T) -> Unit = {}) =
        work({ Collections.change(it, edit) }) { made ->
            onChanged()
            then(made)
        }

    /** Lists the collection of [id] again, if it is what is on screen. */
    private fun reload(id: String) {
        if (browser.folder?.place?.contentEquals(collectionPlace(id)) == true) browser.reload()
    }

    private fun say(text: String, undo: (() -> Unit)? = null) = views.notes.say(text,
        action = undo?.let { MessageAction(activity.getString(R.string.undo), run = it) })

    private fun items(count: Int) =
        activity.resources.getQuantityString(R.plurals.items, count, count)

    private fun newId() = UUID.randomUUID().toString()

    /**
     * The "Add to collection" sheet for [paths], those in [folders] being folders. [suggested] is
     * the name a new collection starts with, and [done] is told once they have been added.
     */
    fun offer(
        paths: List<ByteArray>, suggested: String = "", folders: Set<String> = emptySet(),
        done: () -> Unit = {},
    ) {
        if (paths.isEmpty()) return
        work({ context ->
            val keys = paths.map(::keyOf)
            Collections.read(context) { list ->
                list.byUse().map { collection ->
                    val has = collection.members.filter { it.present }
                        .mapTo(HashSet()) { keyOf(it.path) }
                    Offered(collection.id, collection.name, has.size, keys.all { it in has })
                }
            }
        }) { offered -> showOffer(offered, paths, suggested, folders, done) }
    }

    private fun showOffer(
        offered: List<Offered>, paths: List<ByteArray>, suggested: String, folders: Set<String>,
        done: () -> Unit,
    ) {
        val one = paths.singleOrNull()
        val name = one?.let { String(nameIn(it), Charsets.UTF_8) }
        val folder = one != null && keyOf(one) in folders
        val about = About(
            if (folder) ICON_FOLDER else name?.let(::iconFor) ?: ICON_FILE,
            name ?: items(paths.size), count = if (one == null) paths.size else 0)
        val entries = ArrayList<SheetItem>()
        entries += SheetItem(activity.getString(R.string.new_collection), single = false,
            icon = R.drawable.ic_new_folder) {
            views.hideSheet()
            askName(activity, views, R.string.new_collection, suggested) { typed ->
                add(null, typed, paths, folders, done)
            }
        }
        for (into in offered) {
            val holds = if (!into.hasAll) null else activity.getString(
                if (one == null) R.string.has_these else R.string.has_this)
            entries += SheetItem(into.name, single = false, icon = R.drawable.ic_collection,
                detail = listOfNotNull(items(into.count), holds).joinToString(DOT)) {
                views.hideSheet()
                if (into.hasAll) say(activity.getString(R.string.already_in, into.name))
                else add(into.id, into.name, paths, folders, done)
            }
        }
        views.sheets.menu(activity.getString(R.string.add_to_collection), about, entries,
            details = true)
    }

    /** Into the collection of [id], or with none a new one called [name]. */
    private fun add(
        id: String?, name: String, paths: List<ByteArray>, folders: Set<String>, done: () -> Unit,
    ) {
        work({ context ->
            val members = Collections.members(paths, folders)
            if (members.isEmpty()) null else Collections.change(context) { list ->
                val now = System.currentTimeMillis()
                val into = if (id != null) list.get(id) else list.create(newId(), name, now)
                into?.let { Added(it.id, it.name, list.add(it.id, members, now), id == null) }
            }
        }) { added ->
            if (added == null) return@work say(activity.getString(R.string.not_added))
            done()
            onChanged()
            if (added.paths.isEmpty()) {
                return@work say(activity.getString(R.string.already_in, added.name))
            }
            say(activity.getString(R.string.added_to, added.name)) {
                change({ list ->
                    if (added.created) list.delete(added.id)
                    else list.remove(added.id, added.paths)
                }) {
                    reload(added.id)
                    say(activity.getString(R.string.removed_from, added.name))
                }
            }
        }
    }

    /** A new, empty one. */
    fun create() = askName(activity, views, R.string.new_collection, "") { name ->
        change({ it.create(newId(), name, System.currentTimeMillis()) })
    }

    /** Keeps a search and its filters as a collection that fills itself; asks for its name. */
    fun save(query: String, filters: String) =
        askName(activity, views, R.string.save_as_collection, query.trim()) { name ->
            change({
                it.create(newId(), name, System.currentTimeMillis(), SavedSearch(query, filters))
            }) { say(activity.getString(R.string.saved_as_collection)) }
        }

    /** The collection of [id] is being looked at, which puts it first in the sheet. */
    fun opened(id: String) {
        val app = activity.applicationContext
        Work.collections.execute {
            Collections.change(app) { it.get(id)?.used = System.currentTimeMillis() }
        }
    }

    /** The rows a menu offers for [id]; [ordering] adds those that move it in the list. */
    fun menuItems(id: String, ordering: Boolean = false): List<SheetItem> = buildList {
        val brief = Collections.brief(id) ?: return@buildList
        add(views.sheetItem(R.string.rename, R.drawable.ic_rename) {
            askName(activity, views, R.string.rename_collection, brief.name, rename = true) { next ->
                change({ it.rename(id, next) })
            }
        })
        add(views.sheetItem(if (brief.pinned) R.string.take_off_home else R.string.pin_to_home,
            if (brief.pinned) R.drawable.ic_hide else R.drawable.ic_star) { pin(id, !brief.pinned) })
        if (ordering && brief.above) {
            add(views.sheetItem(R.string.move_up, R.drawable.ic_move_up) { change({ it.shift(id, -1) }) })
        }
        if (ordering && brief.below) {
            add(views.sheetItem(R.string.move_down, R.drawable.ic_move_down) { change({ it.shift(id, 1) }) })
        }
        if (!brief.saved) add(views.sheetItem(R.string.share_all, R.drawable.ic_share) { shareAll(id) })
        add(views.sheetItem(R.string.delete_collection, R.drawable.ic_delete) { delete(listOf(id)) })
    }

    fun menu(id: String, ordering: Boolean = false) {
        // Home shows its row from a small file of its own, before the collections have been read.
        val name = Collections.brief(id)?.name
            ?: return work(Collections::load) { if (Collections.brief(id) != null) menu(id, ordering) }
        views.sheets.menu(name, null, menuItems(id, ordering), heading = true)
    }

    private fun pin(id: String, on: Boolean) = change({ it.pin(id, on) }) { done ->
        say(if (done) {
            activity.getString(if (on) R.string.pinned else R.string.unpinned)
        } else {
            activity.getString(R.string.home_full)
        })
    }

    private fun shareAll(id: String) = work({ context ->
        Collections.look(context, listOf(id))
        Collections.stored(context, id)
    }) { members ->
        val shared = members.filter { !it.folder }.map { it.path }
        when {
            shared.size > SHARE_LIMIT ->
                say(activity.getString(R.string.share_limit, SHARE_LIMIT))
            shared.isNotEmpty() -> files.share(shared)
            members.isNotEmpty() -> say(activity.getString(R.string.no_folder_share))
            else -> say(activity.getString(R.string.nothing_to_share))
        }
    }

    /** Something is being looked up before it is asked about. */
    private var preparing = false

    /**
     * Deletes the collections of [ids]. Where they have files, asks whether those go to the
     * recycle bin too. [done] is told once deleting has begun.
     */
    fun delete(ids: List<String>, done: () -> Unit = {}) {
        if (ids.isEmpty() || preparing || views.sheetShown) return
        preparing = true
        val ready = SearchIndex.state == SearchIndex.State.READY
        work({ context ->
            val found = Collections.deletionOf(context, ids) {
                if (ready) savedMatches(context, it) else null
            }
            found to ids.mapNotNull { Collections.brief(it)?.name }
        }) { (found, names) ->
            preparing = false
            if (views.sheetShown || names.isEmpty()) return@work
            if (found.files.isEmpty() && !found.unlisted) keepFiles(ids, names, done)
            else ask(ids, names, found, done)
        }
    }

    private fun ask(ids: List<String>, names: List<String>, found: Deletion, done: () -> Unit) {
        val words = activity.resources
        val title = names.singleOrNull()?.let { activity.getString(R.string.delete_named, it) }
            ?: words.getQuantityString(R.plurals.delete_collections, names.size, names.size)
        val keep = Choice(activity.getString(R.string.keep_files), filled = true) {
            keepFiles(ids, names, done)
        }
        if (found.unlisted) {
            return views.sheets.ask(title, null, activity.getString(R.string.files_unlisted), keep)
        }
        val folders = found.files.map { it.folder }
        val what = words.counted(folders)
        val message = listOfNotNull(
            words.getQuantityString(R.plurals.delete_files_message, names.size, what),
            activity.getString(R.string.folders_go_whole).takeIf { true in folders },
            when {
                found.searched == 0 -> null
                // Of one file there is no "of them".
                found.files.size == 1 -> activity.getString(R.string.file_search_found)
                else -> words.getQuantityString(
                    R.plurals.search_found, found.searched, found.searched)
            },
            when {
                found.shared == 0 -> null
                found.files.size == 1 -> activity.getString(R.string.file_also_elsewhere)
                else -> words.getQuantityString(
                    R.plurals.files_also_elsewhere, found.shared, found.shared)
            },
        ).joinToString(" ")
        views.sheets.ask(title, null, message, keep,
            Choice(activity.getString(R.string.delete_files_too, what), danger = true) {
                withFiles(ids, found.files, done)
            })
    }

    /** Back from a collection that is going. */
    private fun leave(ids: List<String>) {
        val place = browser.folder?.place ?: return
        if (ids.any { place.contentEquals(collectionPlace(it)) }) browser.goBack()
    }

    private fun keepFiles(ids: List<String>, names: List<String>, done: () -> Unit) {
        done()
        change({ it.delete(ids) }) { deleted ->
            if (deleted.isEmpty()) return@change
            leave(ids)
            say(names.singleOrNull()?.let { activity.getString(R.string.collection_deleted, it) }
                ?: activity.resources.getQuantityString(
                    R.plurals.collections_deleted, deleted.size, deleted.size)) {
                change({ it.restore(deleted) })
            }
        }
    }

    /**
     * Moves [files] to the recycle bin as any delete does, and deletes the collections once all
     * of them are there: with any left behind, the collections stay. Undo brings back both.
     */
    private fun withFiles(ids: List<String>, files: List<Doomed>, done: () -> Unit) {
        val plan = Plan(OpKind.TRASH, files.map { it.path }, files.map { nameIn(it.path) },
            files.map { it.folder })
        // Nothing of the activity is held: it may be another by the end.
        val app = activity.applicationContext
        var deleted = emptyList<IndexedValue<FileCollection>>()
        plan.followed = { outcomes ->
            if (outcomes.all { it is Outcome.Done }) {
                deleted = Collections.change(app) { it.delete(ids) }
            }
        }
        plan.undone = {
            if (deleted.isNotEmpty()) {
                Collections.change(app) { it.restore(deleted) }
                // Its files were marked as in the bin when it went.
                Collections.look(app, ids)
            }
        }
        // Refused while something else is running: then everything stays as it is.
        if (!browser.actions.results.run(plan)) return
        done()
        leave(ids)
    }

    /** Takes [paths] out of [id]. Its files stay where they are. */
    fun removeFrom(id: String, paths: List<ByteArray>) =
        change({ it.remove(id, paths) }) { removed ->
            val name = Collections.brief(id)?.name ?: return@change
            if (removed.isEmpty()) return@change
            reload(id)
            say(activity.resources.getQuantityString(
                R.plurals.taken_out, removed.size, name)) {
                change({ it.putBack(id, removed) }) { reload(id) }
            }
        }
}
