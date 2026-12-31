package app.blitzfiles.search

import app.blitzfiles.core.Inside
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Files found by what is in them: paths, the page each has the word on, and the word. */
class InsideHits(val paths: List<ByteArray>, val pages: IntArray, val terms: List<String>) {
    val size get() = paths.size

    companion object {
        val NONE = InsideHits(emptyList(), IntArray(0), emptyList())

        /** Reads what `NativeDocs.search` gives; anything else is no hits. */
        fun parse(bytes: ByteArray): InsideHits {
            if (bytes.size < 4) return NONE
            val length = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
            if (length <= 0 || length > bytes.size - 4) return NONE
            val list = PackedList(bytes.copyOfRange(4, 4 + length))
            val pagesAt = 4 + length
            if (list.error != 0 || pagesAt + list.count > bytes.size) return NONE
            val terms = String(bytes, pagesAt + list.count, bytes.size - pagesAt - list.count,
                Charsets.UTF_8).split('\n')
            return InsideHits(List(list.count, list::entry),
                IntArray(list.count) { bytes[pagesAt + it].toInt() and 0xff },
                List(list.count) { terms.getOrElse(it) { "" } })
        }
    }
}

/**
 * [results], which names found, followed by those of [hits] that aren't among them. Nothing
 * before them moves.
 */
fun withInside(results: Listing, hits: InsideHits): Listing {
    val named = results.inside?.from ?: results.list.count
    val have = HashSet<String>(named * 2)
    val entries = ArrayList<ByteArray>(named + hits.size)
    val types = ArrayList<Byte>(named + hits.size)
    for (i in 0 until named) {
        val entry = results.list.entry(i)
        have.add(keyOf(entry))
        entries.add(entry)
        types.add(results.list.type(i).toByte())
    }
    val kept = (0 until hits.size).filter { keyOf(hits.paths[it]) !in have }
    for (i in kept) {
        entries.add(hits.paths[i])
        types.add(0)
    }
    return Listing(null, PackedList(packList(entries, types.toByteArray())), results.words).also {
        it.extraFrom = results.extraFrom
        it.similarFrom = results.similarFrom
        it.more = results.more
        if (kept.isNotEmpty()) {
            it.inside = Inside(named, IntArray(kept.size) { k -> hits.pages[kept[k]] },
                kept.map { k -> hits.terms[k] })
        }
    }
}

/**
 * [results] with what [previous] had found inside files, so that those rows don't blink out
 * while the same is looked up for the new words.
 */
fun carriedInside(results: Listing, previous: Listing?): Listing {
    val old = previous?.inside ?: return results
    val count = previous.list.count - old.from
    val made = withInside(results, InsideHits(
        List(count) { previous.list.entry(old.from + it) }, old.pages, old.terms))
    val inside = made.inside ?: return made
    val lines = HashMap<String, Int>()
    for (i in 0 until count) lines[keyOf(previous.list.entry(old.from + i))] = i
    for (k in inside.pages.indices) {
        val at = lines[keyOf(made.list.entry(inside.from + k))] ?: continue
        inside.lines.set(k, old.lines.get(at))
    }
    return made
}
