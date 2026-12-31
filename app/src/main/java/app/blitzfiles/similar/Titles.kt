package app.blitzfiles.similar

import android.content.Context
import android.util.LruCache
import app.blitzfiles.NativeCore
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.documents.Documents
import app.blitzfiles.documents.NativeDocs
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Far more than is looked at in one sitting, at about a hundred bytes each. */
private const val KEPT = 2000
private const val SLASH = '/'.code.toByte()
private val PDF = ".pdf".toByteArray()

/** A document's title, for a file of this size and time. */
class Title(val text: String, val size: Long, val mtime: Long)

/** Whether the path or name that ends at [end] is a PDF's: told from the bytes, at no cost. */
fun isPdfName(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): Boolean {
    if (end - start <= PDF.size || bytes[end - PDF.size - 1] == SLASH) return false
    return PDF.indices.all { (bytes[end - PDF.size + it].toInt() or 0x20).toByte() ==
        (PDF[it].toInt() or 0x20).toByte() }
}

/**
 * The titles of documents whose names say nothing. They are looked up off the main thread for
 * the rows that are seen, and kept by path for the rows to take.
 */
object Titles {
    private val known by lazy { LruCache<String, Title>(KEPT) }

    /** Forgets all, as when PDFs are no longer searched. */
    fun clear() = known.evictAll()

    private fun pdf(listing: Listing, i: Int) = listing.list.type(i) != PackedList.DIRECTORY &&
        isPdfName(listing.list.bytes, listing.list.start(i), listing.list.end(i))

    /** The title row [i] shows. None if its size or time is known to differ. Any thread. */
    fun of(listing: Listing, i: Int): String? {
        if (listing.archive != null || !pdf(listing, i)) return null
        val title = known.get(keyOf(listing.path(i))) ?: return null
        val size = listing.size(i)
        if (size >= 0 && (size != title.size || listing.modified(i) != title.mtime)) return null
        return title.text
    }

    /** A name for a collection of [paths], from the titles known of them and their names. */
    fun nameFor(paths: List<ByteArray>): String = if (paths.size < 2) "" else collectionName(
        paths.map { String(nameIn(it), Charsets.UTF_8) },
        paths.map { known.get(keyOf(it))?.text.orEmpty() })

    /** Whether rows [from] to [to] have any to ask about: a folder without PDFs has none. */
    fun wanted(listing: Listing, from: Int, to: Int) = listing.archive == null &&
        (maxOf(0, from)..minOf(to, listing.list.count - 1)).any { pdf(listing, it) }

    /** Looks up the PDFs of rows [from] to [to]. True if a row now says something else. Blocking. */
    fun load(context: Context, root: ByteArray, listing: Listing, from: Int, to: Int): Boolean {
        if (listing.archive != null) return false
        val paths = (maxOf(0, from)..minOf(to, listing.list.count - 1))
            .filter { pdf(listing, it) }.map(listing::path)
        if (paths.isEmpty()) return false
        var changed = false
        find(context, root, paths).forEachIndexed { i, found ->
            val key = keyOf(paths[i])
            val old = known.get(key)
            if (old?.text == found?.text && old?.size == found?.size &&
                old?.mtime == found?.mtime) return@forEachIndexed
            if (found == null) known.remove(key) else known.put(key, found)
            changed = true
        }
        return changed
    }

    /**
     * For each path, the title to show with it, or null: the name says nothing, a title was
     * found, and the file, which is now [at], is the one that was read. Blocking.
     */
    fun find(
        context: Context, root: ByteArray, paths: List<ByteArray>, at: List<ByteArray> = paths,
    ): List<Title?> {
        val none = List<Title?>(paths.size) { null }
        if (paths.isEmpty() || !Documents.searching(context)) return none
        Documents.open(context)
        val read = LongArray(paths.size * 2)
        val bytes = NativeDocs.titles(packList(paths), read)
        if (bytes.size < 4 + paths.size ||
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0) != paths.size) return none
        val texts = String(bytes, 4 + paths.size, bytes.size - 4 - paths.size, Charsets.UTF_8)
            .split('\n')
        val found = paths.indices.filter { bytes[4 + it].toInt() == 1 && texts[it].isNotEmpty() }
        if (found.isEmpty()) return none
        val now = LongArray(found.size * 2) { -1 }
        NativeCore.statEntries(root, packList(found.map { at[it] }), 0, found.size, now)
        val out = none.toMutableList()
        found.forEachIndexed { k, i ->
            if (now[k * 2] == read[i * 2] && now[k * 2 + 1] == read[i * 2 + 1]) {
                out[i] = Title(texts[i], read[i * 2], read[i * 2 + 1])
            }
        }
        return out
    }

    /** Gives [then] the title of [path] on the main thread; at once if it can't have one. */
    fun ask(context: Context, root: ByteArray, path: ByteArray?, then: (String?) -> Unit) {
        if (path == null || !isPdfName(path)) return then(null)
        val app = context.applicationContext
        Work.stat.execute {
            val title = find(app, root, listOf(path))[0]?.text
            Work.main.post { then(title) }
        }
    }
}
