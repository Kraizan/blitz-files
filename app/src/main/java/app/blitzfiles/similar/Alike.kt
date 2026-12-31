package app.blitzfiles.similar

import android.content.Context
import app.blitzfiles.NativeCore
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import app.blitzfiles.documents.Documents
import app.blitzfiles.documents.Indexer
import app.blitzfiles.documents.NativeDocs
import app.blitzfiles.external.Modes
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** More than anyone reads through: a screen holds a dozen. */
private const val MOST = 50
/** What a place starts with that is a "More like this" list. No path does. */
private const val PLACE: Byte = 1

/** What makes a listing a "More like this" list: where it is, and which entries are copies. */
class Alike(val place: ByteArray, private val copies: Set<String>) {
    fun isCopy(path: ByteArray) = keyOf(path) in copies
}

/** "More like this": a file, and the documents most like it under it. */
object AlikeList {
    fun place(path: ByteArray) = byteArrayOf(PLACE) + path

    /** The file [place] is the list of, or null if it is somewhere else. */
    fun pathOf(place: ByteArray): ByteArray? =
        if (place.size < 2 || place[0] != PLACE) null else place.copyOfRange(1, place.size)

    /** Whether [path] is of a kind that is read, so that others can be compared with it. */
    fun offered(context: Context, path: ByteArray) =
        !Modes.active && isPdfName(path) && Documents.searching(context)

    /** Calls [then] if the file at [path] has been read, and [unread] if it hasn't. */
    fun whenRead(context: Context, path: ByteArray, unread: () -> Unit, then: () -> Unit) {
        val app = context.applicationContext
        Indexer.background({
            Documents.open(app)
            NativeDocs.status(path)
        }) { status ->
            // One with no text was read too: its list says why it is empty.
            if (status == NativeDocs.READ || status == NativeDocs.EMPTY) then() else unread()
        }
    }

    private fun listing(path: ByteArray, others: List<ByteArray>, copies: Set<String>) =
        Listing(null, PackedList(packList(listOf(path) + others))).also {
            it.alike = Alike(place(path), copies)
        }

    /** The file by itself, which the list opens with while the others are looked for. */
    fun alone(place: ByteArray) = listing(pathOf(place)!!, emptyList(), emptySet())

    /** The search under way, or 0. Main thread. */
    private var ticket = 0

    /** Leaving the list stops the search. Main thread. */
    fun cancel() {
        if (ticket != 0) NativeCore.indexCancel(ticket)
        ticket = 0
    }

    /** Looks for the list of [place] and gives it to [done] on the main thread. */
    fun find(context: Context, place: ByteArray, done: (Listing) -> Unit) {
        val app = context.applicationContext
        val path = pathOf(place)!!
        // The engine cancels by ticket, and tickets are shared with search.
        val own = ++Work.searchTicket
        ticket = own
        Indexer.background({
            val start = Perf.now()
            Documents.open(app)
            val made = parse(path, NativeDocs.similar(path, MOST, own))
            Perf.log("moreLike ms=${Perf.ms(start)} matches=${maxOf(0, made.list.count - 1)}")
            made
        }) { made ->
            // Cancelled, an empty answer says nothing.
            if (made.list.count > 0 || own == Work.searchTicket) done(made)
        }
    }

    /** Reads what `NativeDocs.similar` gives; with no matches the list is empty. */
    fun parse(path: ByteArray, bytes: ByteArray): Listing {
        val none = Listing(null, PackedList(packList(emptyList()))).also {
            it.alike = Alike(place(path), emptySet())
        }
        if (bytes.size < 4) return none
        val length = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
        if (length <= 0 || length > bytes.size - 4) return none
        val list = PackedList(bytes.copyOfRange(4, 4 + length))
        if (list.error != 0 || list.count == 0) return none
        val others = List(list.count, list::entry)
        // The type byte says which are copies.
        val copies = (0 until list.count).filter { list.type(it) == 1 }
            .mapTo(HashSet()) { keyOf(others[it]) }
        return listing(path, others, copies)
    }
}
