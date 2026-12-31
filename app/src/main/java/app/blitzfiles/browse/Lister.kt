package app.blitzfiles.browse

import app.blitzfiles.core.Volumes
import android.app.Activity
import android.os.CancellationSignal
import android.os.OperationCanceledException
import app.blitzfiles.NativeCore
import app.blitzfiles.archive.archiveListing
import app.blitzfiles.core.Bin
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Order
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.core.Work
import app.blitzfiles.home.Category
import app.blitzfiles.home.CategoryFiles
import app.blitzfiles.home.homeRecent
import app.blitzfiles.home.queryCategory
import app.blitzfiles.home.storedCollection
import app.blitzfiles.ops.Operations
import app.blitzfiles.similar.AlikeList

/** Rows laid out before a list is shown: a little more than a screenful. */
internal const val FIRST_ROWS = 20
internal const val FIRST_CELLS = 30

enum class Source { INDEX, DISK, MEDIA }

class Found(val listing: Listing, val source: Source, val nativeMs: String) {
    var sortMs = ""
    var prepareMs = ""
    var prepareParts = ""

    /** Only what home had of it: the whole list is still to come. */
    var partial = false

    /** Whether storage may differ from what this shows. */
    val unchecked get() = source == Source.INDEX || listing.keptStats
}

/**
 * An index lookup or MediaStore query started when a finger went down on a folder or category.
 * All but [signal] is main-thread.
 */
class Prefetch(val dir: ByteArray) {
    /** Cancelled when the lookup is no longer wanted. */
    val signal = CancellationSignal()
    var done = false
    var found: Found? = null
    var onDone: (() -> Unit)? = null
}

/** Reads folders and categories off the main thread, ready to be shown. */
class Lister(
    private val activity: Activity,
    private val root: ByteArray,
    private val pane: ListPane,
) {
    /** Compares a listing that may be behind storage with it. Runs on the checking thread. */
    lateinit var check: (shown: Listing, id: Int) -> Unit

    /** Only the latest navigation is applied. Read by the listing thread. */
    @Volatile
    var navigation = 0

    private var prefetch: Prefetch? = null

    /** The lookup of [dir] already under way, if there is one, which is then the caller's. */
    fun take(dir: ByteArray): Prefetch? {
        val ready = prefetch?.takeIf { it.dir.contentEquals(dir) }
        prefetch = null
        return ready
    }

    /**
     * Lists [dir] off the main thread, in its chosen order. A folder comes from the index if it
     * has it, and is then checked against storage; a category comes from MediaStore, until
     * [signal] is cancelled. [done] is skipped if another navigation has started. A [ready] lookup
     * is used in place of a new one, at once if it has finished.
     */
    fun list(
        dir: ByteArray, id: Int, prepareFrom: Int, signal: CancellationSignal,
        ready: Prefetch? = null, disk: Boolean = false, done: (Found) -> Unit,
    ) {
        if (AlikeList.pathOf(dir) != null) return listAlike(dir, id, disk, done)
        if (ready != null) {
            val use = use@{
                if (id != navigation || activity.isDestroyed) return@use
                val found = ready.found
                if (found == null) {
                    // The index doesn't have it.
                    list(dir, id, prepareFrom, signal, null, disk, done)
                } else {
                    done(found)
                    if (found.unchecked) Work.check.execute { check(found.listing, id) }
                }
            }
            if (ready.done) use() else ready.onDone = use
            return
        }
        val width = pane.width()
        Work.list.execute {
            if (id != navigation) return@execute
            val category = Category.at(dir)
            // Recent opens with what home already has of it.
            val known = if (category == Category.RECENT && !disk) homeRecent() else null
            val found = if (known != null) {
                val listing = Listing(null, PackedList(known.list), category = category)
                listing.dates = known.dates
                Found(listing, Source.MEDIA, "0.0").also { it.partial = true }
            } else if (category == Category.COLLECTION && !disk) {
                // At once from what is kept, then checked against storage.
                val order = Prefs.order(activity, dir)
                categoryFound(category, dir, order,
                    storedCollection(activity, dir, order.by == SORT_SIZE), Perf.now())
                    .also { it.partial = true }
            } else if (category != null) {
                // An error if the query failed; after a cancellation, nothing reads it.
                fromMedia(category, dir, signal) ?: Found(
                    Listing(null, PackedList(ByteArray(0)), category = category), Source.MEDIA, "")
            } else {
                val flags = Prefs.flags(activity)
                // The index may still be behind what the app itself has changed.
                val indexed =
                    if (disk || Operations.isChanged(dir)) null else fromIndex(dir, flags)
                indexed ?: fromArchive(dir, flags) ?: run {
                    val start = Perf.now()
                    val packed = Bin.listDir(root, dir, flags)
                    Found(Listing(dir, packed).also { it.flags = flags }, Source.DISK, Perf.ms(start))
                }
            }
            if (signal.isCanceled) return@execute
            arrange(found, { id != navigation || signal.isCanceled }) { arranged, rows ->
                prepare(rows, arranged, prepareFrom, width)
                Work.main.post {
                    if (id == navigation && !activity.isDestroyed) done(arranged)
                }
                // Queued after the post above, so its result can only arrive later.
                if (arranged.unchecked) Work.check.execute { check(arranged.listing, id) }
            }
        }
    }

    /** The file at once, then, asked to read again, what is like it. */
    private fun listAlike(place: ByteArray, id: Int, again: Boolean, done: (Found) -> Unit) {
        fun deliver(listing: Listing, partial: Boolean) {
            if (id != navigation || activity.isDestroyed) return
            done(Found(listing, Source.MEDIA, "").also { it.partial = partial })
        }
        if (again) AlikeList.find(activity, place) { deliver(it, partial = false) }
        else Work.main.post { deliver(AlikeList.alone(place), partial = true) }
    }

    /**
     * Gives [found] its view and order, then calls [then] with the rows to lay it out with. That
     * is at once, unless every entry must be stat'ed first, which happens on the sorting thread.
     */
    private fun arrange(found: Found, cancelled: () -> Boolean, then: (Found, RowFactory) -> Unit) {
        val listing = found.listing
        // Already in its order, and always a list: there is nothing on storage to read.
        if (listing.archive != null) return then(found, pane.listRows)
        listing.grid = Prefs.grid(activity, listing.place ?: return)
        val dir = listing.dir
        val order = if (dir != null) Prefs.order(activity, dir) else listing.order
        val asListed = if (dir != null) order.isName
            else listing.category?.sortable != true || order.isNewest || listing.list.error != 0
        if (asListed) return then(found, pane.listRows)
        fun sorted(rows: RowFactory) {
            val start = Perf.now()
            val next = if (dir == null) Sorting.category(listing, order)
                else Sorting.arrange(dir, listing.raw, order, listing.flags, useKept = true, cancelled = cancelled)
                    ?: return
            next.grid = listing.grid
            val result = Found(next, found.source, found.nativeMs)
            result.sortMs = Perf.ms(start)
            then(result, rows)
        }
        // A category's dates and sizes came with it, but there may be a great many.
        if (order.needsStats || dir == null) Work.sort.execute { if (!cancelled()) sorted(pane.sortRows) }
        else sorted(pane.listRows)
    }

    /** Lays out the first screenful from [from]. */
    private fun prepare(rows: RowFactory, found: Found, from: Int, width: Int) {
        val start = Perf.now()
        val count = if (found.listing.grid) FIRST_CELLS else FIRST_ROWS
        rows.prepare(found.listing, from, from + count, width)
        found.prepareMs = Perf.ms(start)
        found.prepareParts = rows.parts()
    }

    private fun fromIndex(dir: ByteArray, flags: Int): Found? {
        val start = Perf.now()
        val packed = PackedList(NativeCore.indexList(dir, flags))
        if (packed.error != 0) return null
        return Found(Listing(dir, Bin.hide(root, dir, packed)).also { it.flags = flags }, Source.INDEX, Perf.ms(start))
    }

    private fun fromArchive(dir: ByteArray, flags: Int): Found? {
        val start = Perf.now()
        val listing = archiveListing(Volumes.of(dir)?.root ?: root, dir, flags and NativeCore.FLAG_SHOW_HIDDEN != 0) {
            Prefs.order(activity, dir)
        } ?: return null
        listing.flags = flags
        return Found(listing, Source.DISK, Perf.ms(start))
    }

    /**
     * The category of [shown] as MediaStore has it now, in its order, without navigating. Null
     * if the query failed. Blocking.
     */
    fun query(category: Category, place: ByteArray = category.place): Listing? {
        val found = fromMedia(category, place, CancellationSignal())?.listing ?: return null
        if (found.list.error != 0) return null
        return if (!category.sortable || found.order.isNewest) found
        else Sorting.category(found, found.order)
    }

    private fun fromMedia(
        category: Category, place: ByteArray, signal: CancellationSignal,
    ): Found? {
        val start = Perf.now()
        val order = Prefs.order(activity, place)
        // A press that turned into a scroll cancels this, which the query says by throwing.
        val files = try {
            queryCategory(activity, category, signal, order.by == SORT_SIZE, place)
        } catch (e: OperationCanceledException) {
            null
        } ?: return null
        return categoryFound(category, place, order, files, start)
    }

    private fun categoryFound(
        category: Category, place: ByteArray, order: Order, files: CategoryFiles, start: Long,
    ): Found {
        val listing = Listing(null, PackedList(files.list), category = category)
        listing.order = order
        listing.dates = files.dates
        listing.sizes = files.sizes
        listing.sets = files.sets
        if (category == Category.COLLECTION) listing.collection = place
        return Found(listing, Source.MEDIA, Perf.ms(start))
    }

    /**
     * Looks [dir] up in the index or MediaStore only. Nothing shows. Storage is touched only for
     * the stats that a sort by date or size needs.
     */
    fun startPrefetch(dir: ByteArray) {
        dropPrefetch()
        val next = Prefetch(dir)
        prefetch = next
        // Makes the list now if this is its first use, before the finger lifts.
        val width = pane.adapter.rowWidth()
        fun finish(found: Found?) {
            Work.main.post {
                next.found = found
                next.done = true
                next.onDone?.invoke()
            }
        }
        Work.list.execute {
            if (next.signal.isCanceled) return@execute
            val category = Category.at(dir)
            val found = if (category != null) fromMedia(category, dir, next.signal)
                else if (Operations.isChanged(dir)) null
                else fromIndex(dir, Prefs.flags(activity))
            if (found == null) return@execute finish(null)
            arrange(found, { next.signal.isCanceled }) { arranged, rows ->
                prepare(rows, arranged, 0, width)
                finish(arranged)
            }
        }
    }

    fun dropPrefetch() {
        prefetch?.signal?.cancel()
        prefetch = null
    }
}
