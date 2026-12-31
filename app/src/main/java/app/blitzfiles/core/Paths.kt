package app.blitzfiles.core

import app.blitzfiles.NativeCore
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val SLASH = '/'.code.toByte()

/** [bytes] as a String, if they are valid UTF-8 and so lose nothing by it; else null. */
fun textOf(bytes: ByteArray): String? =
    String(bytes, Charsets.UTF_8).takeIf { it.toByteArray().contentEquals(bytes) }

/** A path as a map key, byte for byte. */
fun keyOf(path: ByteArray) = String(path, Charsets.ISO_8859_1)

fun nameIn(path: ByteArray): ByteArray = path.copyOfRange(path.lastIndexOf(SLASH) + 1, path.size)

fun parentPath(path: ByteArray): ByteArray = path.copyOf(maxOf(0, path.lastIndexOf(SLASH)))

fun childPath(dir: ByteArray, name: ByteArray): ByteArray = dir + SLASH + name

private fun lower(byte: Byte) = if (byte in 'A'.code..'Z'.code) (byte + 32).toByte() else byte

/** Whether [path] is [folder] or lies inside it. Storage ignores letter case. */
fun isWithin(path: ByteArray, folder: ByteArray): Boolean {
    if (path.size < folder.size || path.size > folder.size && path[folder.size] != SLASH) return false
    for (i in folder.indices) if (lower(path[i]) != lower(folder[i])) return false
    return true
}

/** [isWithin] for entry [i] of [list], copying nothing. */
fun isWithin(list: PackedList, i: Int, folder: ByteArray): Boolean {
    val from = list.start(i)
    val length = list.end(i) - from
    if (length < folder.size || length > folder.size && list.bytes[from + folder.size] != SLASH) {
        return false
    }
    // From the end, where paths under one root differ.
    for (at in folder.indices.reversed()) {
        if (lower(list.bytes[from + at]) != lower(folder[at])) return false
    }
    return true
}

/** A packed list in the format of DESIGN.md. */
fun packList(names: List<ByteArray>, types: ByteArray = ByteArray(names.size)): ByteArray {
    val blob = names.sumOf { it.size }
    val out = ByteArray(8 + names.size * 5 + blob)
    val buffer = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
    buffer.putInt(names.size)
    var end = 0
    buffer.putInt(0)
    for (name in names) {
        end += name.size
        buffer.putInt(end)
    }
    buffer.put(types)
    for (name in names) buffer.put(name)
    return out
}

/** The entries of [list] that [keep] accepts, or [list] itself if that is all of them. */
fun filterList(list: PackedList, keep: (Int) -> Boolean): PackedList {
    if (list.error != 0 || (0 until list.count).all(keep)) return list
    val kept = (0 until list.count).filter(keep)
    return PackedList(packList(kept.map(list::entry),
        ByteArray(kept.size) { list.type(kept[it]).toByte() }))
}

/** The recycle bin's folder. Nothing that lists files may show it or what is in it. */
object Bin {
    /** The engine's `BIN_NAME`; a test holds them equal. */
    const val NAME = ".blitz-recycle-bin"
    /** The engine's `OLD_BIN_NAME`: a bin still there under what it was called before. */
    const val OLD_NAME = ".bolt-recycle-bin"

    /** [list], the names in [dir], without the bin, old or new. Only a storage root holds one. */
    fun hide(root: ByteArray, dir: ByteArray, list: PackedList): PackedList {
        // Each card and drive has a bin of its own at its top.
        if (!dir.contentEquals(root) && Volumes.at(dir) == null) return list
        val names = arrayOf(NAME.toByteArray(), OLD_NAME.toByteArray())
        return filterList(list) { i ->
            names.none { name ->
                list.end(i) - list.start(i) == name.size &&
                    name.indices.all { lower(list.bytes[list.start(i) + it]) == name[it] }
            }
        }
    }

    /** A folder's listing from storage. Blocking. */
    fun listDir(root: ByteArray, dir: ByteArray, flags: Int): PackedList =
        hide(root, dir, PackedList(NativeCore.listDir(dir, flags)))
}

/**
 * Calls [file] with the name and length of every file in [dir] and below, until [stopped].
 * Returns how many items [dir] itself holds, or -1 if it can't be read. Blocking.
 */
fun walkFiles(dir: ByteArray, stopped: () -> Boolean, file: (ByteArray, Long) -> Unit): Int {
    val left = ArrayDeque<ByteArray>()
    left.add(dir)
    var direct = -1
    var first = true
    while (left.isNotEmpty() && !stopped()) {
        val at = left.removeLast()
        val list = PackedList(NativeCore.listDir(at, NativeCore.FLAG_SHOW_HIDDEN))
        if (first) direct = if (list.error != 0) -1 else list.count
        first = false
        if (list.error != 0 || list.count == 0) continue
        val values = LongArray(list.count * 2) { -1 }
        NativeCore.statEntries(at, list.bytes, 0, list.count, values)
        for (i in 0 until list.count) {
            if (list.type(i) == PackedList.DIRECTORY) left.add(childPath(at, list.entry(i)))
            else if (values[i * 2] >= 0) file(list.entry(i), values[i * 2])
        }
    }
    return direct
}
