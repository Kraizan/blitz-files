package app.blitzfiles.collections

import app.blitzfiles.core.Kept
import app.blitzfiles.core.isWithin
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.mark
import app.blitzfiles.core.moved
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

private const val MAGIC = 0x434f4c31
/** Far more than a person makes; a count past these is a damaged file. */
private const val MOST_COLLECTIONS = 1_000
internal const val MOST_MEMBERS = 100_000
private const val LONGEST_PATH = 8_192
/** As many as home's row holds. */
const val MOST_ON_HOME = 8

/**
 * A file or folder in a collection. Its size and time are what it is known again by when another
 * app has moved it.
 */
class Member(
    override val path: ByteArray, val folder: Boolean, val size: Long, val time: Long,
    /** When it was added, in seconds. */
    val added: Long,
    override val present: Boolean = true,
    /** The app put it in the recycle bin, so it isn't to be looked for. */
    val binned: Boolean = false,
) : Kept<Member> {
    private fun copy(
        path: ByteArray = this.path, size: Long = this.size, time: Long = this.time,
        present: Boolean = this.present, binned: Boolean = this.binned,
    ) = Member(path, folder, size, time, added, present, binned)

    override fun movedTo(next: ByteArray) = copy(path = next, present = true, binned = false)

    override fun there(now: Boolean) = copy(present = now, binned = binned && !now)

    fun inBin() = copy(present = false, binned = true)

    /** As storage has it now. */
    fun found(size: Long, time: Long) =
        if (present && size == this.size && time == this.time) this
        else copy(size = size, time = time, present = true, binned = false)
}

/** A search, with its filters, kept as a collection that fills itself. */
class SavedSearch(val query: String, val filters: String)

class FileCollection(
    val id: String, var name: String, var pinned: Boolean,
    /** When it was last added to or opened, in milliseconds. */
    var used: Long,
    /** Set for a saved search, which has no members of its own. */
    val search: SavedSearch? = null,
) {
    /** In the order they were added. */
    val members = ArrayList<Member>()
}

/** Every collection, in the user's order. Needs no Android. */
class CollectionList {
    val all = ArrayList<FileCollection>()

    fun get(id: String) = all.firstOrNull { it.id == id }

    /** Those on home, in the user's order. */
    fun home() = all.filter { it.pinned }.take(MOST_ON_HOME)

    /** Those that files can be added to, the most recently used first. */
    fun byUse() = all.filter { it.search == null }.sortedByDescending { it.used }

    private val room get() = all.count { it.pinned } < MOST_ON_HOME

    /** A new one, first in order, and on home if there is room. */
    fun create(id: String, name: String, now: Long, search: SavedSearch? = null): FileCollection? {
        if (all.size >= MOST_COLLECTIONS) return null
        return FileCollection(id, name, room, now, search).also { all.add(0, it) }
    }

    /** Adds those of [members] that aren't in it yet, and returns their paths. */
    fun add(id: String, members: List<Member>, now: Long): List<ByteArray> {
        val into = get(id)?.takeIf { it.search == null } ?: return emptyList()
        into.used = now
        val at = HashMap<String, Int>(into.members.size * 2)
        into.members.forEachIndexed { i, member -> at[keyOf(member.path)] = i }
        val added = ArrayList<ByteArray>()
        for (member in members) {
            val there = at[keyOf(member.path)]
            // One that had gone, and now another is at its path, takes the old one's place.
            if (there != null) {
                if (!into.members[there].present) into.members[there] = member
                continue
            }
            if (into.members.size >= MOST_MEMBERS) break
            at[keyOf(member.path)] = into.members.size
            into.members.add(member)
            added.add(member.path)
        }
        return added
    }

    /** Takes [paths] out of it, and returns each with where it was, to put back. */
    fun remove(id: String, paths: List<ByteArray>): List<IndexedValue<Member>> {
        val from = get(id) ?: return emptyList()
        val keys = paths.mapTo(HashSet(), ::keyOf)
        val removed = from.members.withIndex().filter { keyOf(it.value.path) in keys }.toList()
        if (removed.isNotEmpty()) from.members.removeAll { keyOf(it.path) in keys }
        return removed
    }

    /** Undoes [remove]. */
    fun putBack(id: String, removed: List<IndexedValue<Member>>) {
        val into = get(id) ?: return
        val had = into.members.mapTo(HashSet()) { keyOf(it.path) }
        for ((at, member) in removed) {
            if (had.add(keyOf(member.path))) into.members.add(minOf(at, into.members.size), member)
        }
    }

    /** Returns it with where it was, to put back. */
    fun delete(id: String): IndexedValue<FileCollection>? {
        val at = all.indexOfFirst { it.id == id }
        return if (at < 0) null else IndexedValue(at, all.removeAt(at))
    }

    /** Undoes [delete]. */
    fun restore(deleted: IndexedValue<FileCollection>) {
        val (at, collection) = deleted
        if (get(collection.id) != null) return
        // Its place on home may have been taken since.
        if (!room) collection.pinned = false
        all.add(minOf(at, all.size), collection)
    }

    /** Deletes those of [ids] there are, and returns each with where it was then. */
    fun delete(ids: Collection<String>): List<IndexedValue<FileCollection>> = ids.mapNotNull(::delete)

    /** Undoes deleting several: the last one first, so that each finds its place. */
    fun restore(deleted: List<IndexedValue<FileCollection>>) = deleted.asReversed().forEach(::restore)

    fun rename(id: String, name: String) {
        get(id)?.name = name
    }

    /** One place up, or down with [by] 1. */
    fun shift(id: String, by: Int) {
        val at = all.indexOfFirst { it.id == id }
        val to = at + by
        if (at < 0 || to !in all.indices) return
        all.add(to, all.removeAt(at))
    }

    /** False if home has no room for it. */
    fun pin(id: String, on: Boolean): Boolean {
        val collection = get(id) ?: return false
        if (on && !collection.pinned && !room) return false
        collection.pinned = on
        return true
    }

    fun moved(from: ByteArray, to: ByteArray): Boolean {
        var changed = false
        for (collection in all) {
            if (!collection.members.moved(from, to)) continue
            changed = true
            // What it replaced is one with it now.
            val seen = HashSet<String>()
            collection.members.retainAll { seen.add(keyOf(it.path)) }
        }
        return changed
    }

    /** What is at or inside [path] has gone to the recycle bin, or come back from it. */
    fun binned(path: ByteArray, inBin: Boolean): Boolean {
        var changed = false
        for (collection in all) {
            val members = collection.members
            if (!inBin) {
                val back = members.mark { it.present || isWithin(it.path, path) }
                changed = changed || back
                continue
            }
            for (i in members.indices) {
                if (!isWithin(members[i].path, path)) continue
                members[i] = members[i].inBin()
                changed = true
            }
        }
        return changed
    }

    fun write(out: DataOutputStream) {
        fun text(value: String) {
            val bytes = value.toByteArray()
            out.writeInt(bytes.size)
            out.write(bytes)
        }
        out.writeInt(MAGIC)
        out.writeInt(all.size)
        for (collection in all) {
            text(collection.id)
            text(collection.name)
            out.writeBoolean(collection.pinned)
            out.writeLong(collection.used)
            val search = collection.search
            out.writeBoolean(search != null)
            if (search != null) {
                text(search.query)
                text(search.filters)
                continue
            }
            out.writeInt(collection.members.size)
            for (member in collection.members) {
                out.writeInt(member.path.size)
                out.write(member.path)
                out.writeBoolean(member.folder)
                out.writeLong(member.size)
                out.writeLong(member.time)
                out.writeLong(member.added)
                out.writeBoolean(member.present)
                out.writeBoolean(member.binned)
            }
        }
    }

    /**
     * Replaces everything with what [input] holds. False if it is damaged: the collections read
     * whole before that are kept.
     */
    fun read(input: DataInputStream): Boolean {
        all.clear()
        fun bytes(longest: Int): ByteArray {
            val length = input.readInt()
            if (length !in 0..longest) throw IOException("damaged")
            return ByteArray(length).also(input::readFully)
        }
        fun text() = String(bytes(1 shl 20), Charsets.UTF_8)
        fun count(most: Int) = input.readInt().also { if (it !in 0..most) throw IOException("damaged") }
        return try {
            if (input.readInt() != MAGIC) return false
            repeat(count(MOST_COLLECTIONS)) {
                val id = text()
                val name = text()
                val pinned = input.readBoolean()
                val used = input.readLong()
                val search = if (input.readBoolean()) SavedSearch(text(), text()) else null
                val collection = FileCollection(id, name, pinned, used, search)
                if (search == null) repeat(count(MOST_MEMBERS)) {
                    collection.members.add(Member(bytes(LONGEST_PATH), input.readBoolean(),
                        input.readLong(), input.readLong(), input.readLong(), input.readBoolean(),
                        input.readBoolean()))
                }
                all.add(collection)
            }
            true
        } catch (e: IOException) {
            false
        }
    }
}
