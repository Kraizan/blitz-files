package app.blitzfiles.search

import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList

/**
 * The exact results, then the entries of [more] from [from] that aren't among them, of which the
 * first [extra] matched as typed and the rest are similar names.
 */
fun combined(exact: PackedList, more: PackedList, from: Int, extra: Int,
    words: List<String>, to: Int = more.count): Listing {
    val have = HashSet<String>()
    for (i in 0 until exact.count) have.add(keyOf(exact.entry(i)))
    val entries = ArrayList<ByteArray>(exact.count + more.count)
    val types = ArrayList<Byte>(exact.count + more.count)
    for (i in 0 until exact.count) {
        entries.add(exact.entry(i))
        types.add(exact.type(i).toByte())
    }
    var similar = entries.size
    for (i in from until to) {
        if (keyOf(more.entry(i)) in have) continue
        entries.add(more.entry(i))
        types.add(more.type(i).toByte())
        if (i < from + extra) similar++
    }
    return Listing(null, PackedList(packList(entries, types.toByteArray())), words).also {
        it.extraFrom = exact.count
        it.similarFrom = if (similar < entries.size) similar else -1
    }
}
