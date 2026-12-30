package app.blitzfiles.favourites

import app.blitzfiles.core.isWithin
import java.io.DataInputStream
import java.io.DataOutputStream

/** One favourite. A missing one is not shown, but kept until it is removed. */
class Favourite(val path: ByteArray, val folder: Boolean, val present: Boolean = true)

private const val MAGIC = 0x46415631
private const val MOST = 1_000
private const val LONGEST_PATH = 8_192

/** The favourites in the order they were added. Needs no Android. */
class FavouriteList {
    private val entries = ArrayList<Favourite>()

    val all: List<Favourite> get() = entries.toList()

    private fun at(path: ByteArray) = entries.indexOfFirst { it.path.contentEquals(path) }

    fun has(path: ByteArray) = at(path) >= 0

    fun add(path: ByteArray, folder: Boolean) {
        val there = at(path)
        if (there >= 0) entries[there] = Favourite(path, folder)
        else if (entries.size < MOST) entries.add(Favourite(path, folder))
    }

    fun remove(path: ByteArray): Boolean = entries.removeAll { it.path.contentEquals(path) }

    /** [from] is now at [to]: it, and whatever was inside it, keeps its place here. */
    fun moved(from: ByteArray, to: ByteArray): Boolean {
        var changed = false
        for (i in entries.indices) {
            val entry = entries[i]
            if (!isWithin(entry.path, from)) continue
            val next = to + entry.path.copyOfRange(from.size, entry.path.size)
            entries[i] = Favourite(next, entry.folder)
            changed = true
        }
        return changed
    }

    /** Marks what is at or inside [path] as there or not. */
    fun present(path: ByteArray, there: Boolean): Boolean =
        mark { if (isWithin(it.path, path)) there else it.present }

    /** Marks each entry as [there] says, asked in the order of [all]. */
    fun mark(there: (Favourite) -> Boolean): Boolean {
        var changed = false
        for (i in entries.indices) {
            val entry = entries[i]
            val now = there(entry)
            if (now == entry.present) continue
            entries[i] = Favourite(entry.path, entry.folder, now)
            changed = true
        }
        return changed
    }

    fun write(out: DataOutputStream) {
        out.writeInt(MAGIC)
        out.writeInt(entries.size)
        for (entry in entries) {
            out.writeInt(entry.path.size)
            out.write(entry.path)
            out.writeBoolean(entry.folder)
            out.writeBoolean(entry.present)
        }
    }

    /** Replaces the list with what [input] holds, leaving it empty if that is not a list. */
    fun read(input: DataInputStream) {
        entries.clear()
        if (input.readInt() != MAGIC) return
        val count = input.readInt()
        if (count !in 0..MOST) return
        repeat(count) {
            val length = input.readInt()
            if (length !in 1..LONGEST_PATH) return
            val path = ByteArray(length).also(input::readFully)
            entries.add(Favourite(path, input.readBoolean(), input.readBoolean()))
        }
    }
}
