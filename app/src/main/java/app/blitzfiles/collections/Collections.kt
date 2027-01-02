package app.blitzfiles.collections

import android.content.Context
import app.blitzfiles.NativeCore
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.found
import app.blitzfiles.core.isWithin
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.outsideTestRoot
import app.blitzfiles.core.statPaths
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.core.writeWhole
import app.blitzfiles.ops.Outcome
import app.blitzfiles.ops.Plan
import app.blitzfiles.ops.followOperation
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

private const val STORE = "collections.bin"
private const val HOME = "collections.home"
private const val HOME_VERSION = 1
/** What the automatic groups kept, all of it dropped but the saved searches, taken over first. */
private const val OLD_CHOICES = "groups.choices"
private val OLD_FILES = listOf(OLD_CHOICES, "groups.found", "groups.home", "groups.rules")
/** The most names looked up in one opening, and the results looked through for each. */
private const val MOST_SEARCHES = 200
private const val MOST_HITS = 100
/** The newest files a collection's picture is made of. */
private const val PICTURED = 4

/** One place in home's row of collections. */
class HomeCollection(val id: String, val name: String, val count: Int, val saved: Boolean)

/** What the main thread needs of a collection without waiting for anything. */
class Brief(
    val name: String, val pinned: Boolean, val saved: Boolean,
    /** Whether others stand before and after it in the list. */
    val above: Boolean, val below: Boolean,
)

/** A collection as it stands at one moment. */
class CollectionInfo(
    val id: String, val name: String, val pinned: Boolean, val search: SavedSearch?,
    val count: Int, val bytes: Long,
    /** The newest of its files and folders, each with whether it is a folder. */
    val newest: List<Pair<ByteArray, Boolean>>,
)

/**
 * The collections of the process. They are kept in one file, backed up with the favourites, and
 * home's row in a small one of its own, which is all the start reads. Safe on any thread, and
 * everything that waits for storage is to be kept off the main one.
 */
object Collections {
    /** Told on the main thread that home's row differs. */
    var onChange: (() -> Unit)? = null
    /** Told on the main thread that files of this collection have been found again. */
    var onFound: ((id: String) -> Unit)? = null

    private val list = CollectionList()
    private var loaded = false
    /** Read by the main thread without waiting for a save. */
    @Volatile
    private var briefs = emptyMap<String, Brief>()
    /** Orders the writes, apart from the lock on the list. */
    private val saving = Any()
    private var looking = false
    /** Where the next look for moved files starts, so that each gets its turn. */
    private var from = 0

    private fun store(context: Context) = File(context.filesDir, STORE)

    private fun homeFile(context: Context) = File(context.noBackupFilesDir, HOME)

    /** One look at storage, to leave room for the row in the first frame. */
    fun onHome(context: Context) = homeFile(context).exists()

    /** Home's row, read from its small file. Off the main thread. */
    fun home(context: Context): List<HomeCollection> {
        // Without it there is nothing to show, unless it has yet to be made: after an update or
        // a restored backup.
        if (!homeFile(context).exists()) load(context)
        return try {
            DataInputStream(homeFile(context).inputStream().buffered()).use { input ->
                if (input.readInt() != HOME_VERSION) emptyList()
                else List(input.readInt()) {
                    HomeCollection(input.readUTF(), input.readUTF(), input.readInt(),
                        input.readBoolean())
                }
            }
        } catch (e: IOException) {
            emptyList()
        }
    }

    /** Reads the file, once. */
    fun load(context: Context) {
        synchronized(this) {
            if (loaded) return
            loaded = true
            val file = store(context)
            val whole = try {
                !file.exists() || DataInputStream(file.inputStream().buffered()).use(list::read)
            } catch (e: IOException) {
                false
            }
            // Set aside, so that the next save doesn't write over what may yet be got back.
            if (!whole) file.copyTo(File(file.path + ".damaged"), overwrite = true)
            takeOld(context)
            remember()
        }
        publish(context)
    }

    private fun takeOld(context: Context) {
        val choices = File(context.noBackupFilesDir, OLD_CHOICES)
        if (choices.exists()) {
            val searches = try {
                choices.inputStream().buffered().use(::oldSearches)
            } catch (e: IOException) {
                emptyList()
            }
            list.all.addAll(searches.filter { list.get(it.id) == null })
            // Only once they are safely here does the old file go.
            if (searches.isNotEmpty() && !save(context)) return
        }
        for (name in OLD_FILES) {
            File(context.noBackupFilesDir, name).delete()
            File(context.noBackupFilesDir, "$name.tmp").delete()
        }
    }

    private fun remember() {
        briefs = list.all.withIndex().associate { (i, it) ->
            it.id to Brief(it.name, it.pinned, it.search != null, i > 0, i < list.all.lastIndex)
        }
    }

    /** [id], if the collections have been read and have it. Never waits. */
    fun brief(id: String): Brief? = briefs[id]

    /** Changes the collections and keeps them. */
    fun <T> change(context: Context, edit: (CollectionList) -> T): T {
        load(context)
        val result = synchronized(this) { edit(list).also { remember() } }
        save(context)
        publish(context)
        return result
    }

    /** Reads from the collections, without keeping anything. */
    fun <T> read(context: Context, look: (CollectionList) -> T): T {
        load(context)
        return synchronized(this) { look(list) }
    }

    private fun allowed(path: ByteArray): Boolean {
        val chars = String(path, Charsets.UTF_8).toCharArray()
        return !outsideTestRoot(chars, chars.size)
    }

    private fun shown(collection: FileCollection) =
        collection.members.filter { it.present && allowed(it.path) }

    fun infos(context: Context): List<CollectionInfo> = read(context) { list ->
        list.all.map { collection ->
            val members = shown(collection)
            CollectionInfo(collection.id, collection.name, collection.pinned, collection.search,
                members.size, members.sumOf { if (it.folder) 0L else maxOf(0L, it.size) },
                members.takeLast(PICTURED).asReversed().map { it.path to it.folder })
        }
    }

    /** What [paths] are as members, leaving out any that aren't there. Blocking. */
    fun members(paths: List<ByteArray>, folders: Set<String>): List<Member> {
        val wanted = paths.filter(::allowed)
        val values = statPaths(wanted) ?: return emptyList()
        val now = System.currentTimeMillis() / 1000
        return wanted.indices.filter { values.found(it) }.map {
            val path = wanted[it]
            Member(path, keyOf(path) in folders, values[it * 2], values[it * 2 + 1], now)
        }
    }

    /** The files of [id] that were there when last looked at, the newest added first. */
    fun stored(context: Context, id: String): List<Member> =
        read(context) { list -> list.get(id)?.let(::shown)?.asReversed().orEmpty() }

    /**
     * What deleting [ids] with their files would take, as storage has it now. [searched] runs a
     * saved search, or gives null if it can't. Blocking.
     */
    fun deletionOf(
        context: Context, ids: Collection<String>, searched: (SavedSearch) -> List<Doomed>?,
    ): Deletion {
        look(context, ids)
        val (members, searches) = read(context) { list ->
            val chosen = ids.mapNotNull(list::get)
            chosen.flatMap(::shown).map { Doomed(it.path, it.folder) } to chosen.mapNotNull { it.search }
        }
        // Outside the lock: a search takes its time. Only what is on storage now counts.
        fun matches(search: SavedSearch) =
            searched(search)?.filter { allowed(it.path) }?.let(::there)
        return deletion(members, searches.map(::matches)) {
            val (kept, saved) = read(context) { list ->
                val others = list.all.filter { it.id !in ids }
                others.flatMap(::shown).map { Doomed(it.path, it.folder) } to
                    others.mapNotNull { it.search }
            }
            // One whose search can't be run says nothing of what it has.
            kept + saved.flatMap { matches(it).orEmpty() }
        }
    }

    private fun there(found: List<Doomed>): List<Doomed>? {
        val values = statPaths(found.map { it.path }) ?: return null
        return found.filterIndexed { i, _ -> values.found(i) }
    }

    /** Looks at storage for the members of [ids], and keeps what it finds. Blocking. */
    fun look(context: Context, ids: Collection<String>): Boolean {
        val members = read(context) { list ->
            ids.flatMap { list.get(it)?.members.orEmpty() }
        }
        val values = statPaths(members.map { it.path }) ?: return false
        val at = HashMap<Member, Int>(members.size * 2)
        members.forEachIndexed { i, member -> at[member] = i }
        val changed = synchronized(this) {
            var changed = false
            for (id in ids) {
                val kept = list.get(id)?.members ?: continue
                for (i in kept.indices) {
                    // One added or moved meanwhile is left as it is.
                    val was = at[kept[i]] ?: continue
                    val next = if (values.found(was)) {
                        kept[i].found(values[was * 2], values[was * 2 + 1])
                    } else if (kept[i].present) {
                        kept[i].there(false)
                    } else {
                        continue
                    }
                    if (next === kept[i]) continue
                    kept[i] = next
                    changed = true
                }
            }
            changed
        }
        if (changed) {
            save(context)
            publish(context)
        }
        return changed
    }

    /**
     * The files of [id] as storage has them now, the newest added first. Those that have gone
     * are looked for by name behind this, and [onFound] told of any found. Blocking.
     */
    fun check(context: Context, id: String): List<Member> {
        val start = Perf.now()
        look(context, listOf(id))
        val app = context.applicationContext
        synchronized(this) {
            val missing = list.get(id)?.members?.any { !it.present && !it.binned } == true
            if (missing && !looking) {
                looking = true
                Work.collections.execute {
                    try {
                        findAgain(app, id)
                    } finally {
                        synchronized(this) { looking = false }
                    }
                }
            }
        }
        return stored(context, id).also { Perf.log("collection ms=${Perf.ms(start)} count=${it.size}") }
    }

    /** Whether [path]'s card or drive, if it is on one, is in. */
    private fun mounted(path: ByteArray) =
        isWithin(path, storageRootPath().toByteArray()) || Volumes.of(path) != null

    private fun findAgain(context: Context, id: String) {
        Volumes.await()
        val missing = read(context) { list ->
            list.get(id)?.members.orEmpty().filter { !it.present && !it.binned && mounted(it.path) }
        }
        if (missing.isEmpty()) return
        val start = from % missing.size
        from = start + MOST_SEARCHES
        val found = findMoved(missing.drop(start) + missing.take(start), MOST_SEARCHES, { name ->
            // No search is newer than this one, so that none cancels it.
            val hits = PackedList(NativeCore.indexSearch(name, MOST_HITS, Int.MAX_VALUE))
            (0 until hits.count).map(hits::entry)
        }, ::statPaths)
        if (found.isEmpty()) return
        change(context) { list ->
            val members = list.get(id)?.members ?: return@change
            val had = members.mapTo(HashSet()) { keyOf(it.path) }
            for (i in members.indices) {
                val next = found[keyOf(members[i].path)] ?: continue
                if (keyOf(next) !in had) members[i] = members[i].movedTo(next)
            }
        }
        Work.main.post { onFound?.invoke(id) }
    }

    /** An operation of the app's own has ended: members follow what it renamed and moved. */
    fun follow(context: Context, plan: Plan, outcomes: List<Outcome>) {
        // Nothing to follow, and nothing to read, before the first collection is made.
        if (!store(context).exists()) return
        load(context)
        val changed = synchronized(this) {
            followOperation(plan, outcomes, list::moved, list::binned)
        }
        if (!changed) return
        save(context)
        publish(context)
    }

    private fun save(context: Context): Boolean = synchronized(saving) {
        val bytes = ByteArrayOutputStream()
        synchronized(this) { list.write(DataOutputStream(bytes)) }
        writeWhole(store(context), sync = true) { bytes.writeTo(it) }
    }

    /** Writes home's row, if it differs, and says so. */
    private fun publish(context: Context) = synchronized(saving) {
        val row = synchronized(this) {
            list.home().map {
                HomeCollection(it.id, it.name, shown(it).size, it.search != null)
            }
        }
        val file = homeFile(context)
        if (row.isEmpty()) {
            if (file.delete()) Work.main.post { onChange?.invoke() }
            return@synchronized
        }
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeInt(HOME_VERSION)
        out.writeInt(row.size)
        for (collection in row) {
            out.writeUTF(collection.id)
            out.writeUTF(collection.name)
            out.writeInt(collection.count)
            out.writeBoolean(collection.saved)
        }
        val next = bytes.toByteArray()
        val same = try {
            file.readBytes().contentEquals(next)
        } catch (e: IOException) {
            false
        }
        if (!same && writeWhole(file, sync = true) { it.write(next) }) Work.main.post { onChange?.invoke() }
    }
}
