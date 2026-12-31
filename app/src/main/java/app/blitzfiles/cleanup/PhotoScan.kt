package app.blitzfiles.cleanup

import app.blitzfiles.core.Priority
import app.blitzfiles.core.Turns
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Photos decoded at once: more would take the phone from whoever is using it. */
private const val WORKERS = 2
/** The first look makes sets no sooner than this after the last, so that they show as they come. */
private const val REGROUP_MILLIS = 5_000L
/** Making sets may take no more than one part in this of the time. */
private const val REGROUP_SHARE = 5
/** What was learnt is written down this often, so that little is made again if stopped. */
private const val SAVE_MILLIS = 20_000L
private const val JOIN_MILLIS = 250L

/** What a photo's file says, which takes reading it. */
interface Sight {
    /** Null if [looked] failed in a way that may pass. */
    class Looked(val print: Print?)

    fun look(item: Item): Looked?
    fun detail(photo: Photo): Detail?
    /** Null if it couldn't be told. */
    fun identical(a: Photo, b: Photo, stopped: () -> Boolean): Boolean?
}

/**
 * Puts photos that are almost the same into sets, looking only at those that [memoFile] doesn't
 * know and comparing only pairs it has no verdict on. Run on a thread of its own, which it holds
 * until done or [stopped]. Needs no Android.
 */
class PhotoScan(
    private val memoFile: File,
    private val printsFile: File,
    private val sight: Sight,
    private val gate: Gate,
    private val stopped: () -> Boolean,
    /** Done on each thread that decodes, as it starts. */
    private val onThread: () -> Unit = {},
) {
    /** Photos looked at and pairs compared, for the tests. */
    var looked = 0
        private set
    var compared = 0
        private set

    /** Opened only if something has to be looked at or compared. */
    private val cache = lazy { PrintCache(printsFile) }

    /**
     * Sets of [photos], told to [found]: not at all if nothing has changed since they were last
     * made, unless [again]; with [asTheyCome], also the sets so far now and then. [elsewhere] is
     * [PhotoMemo.retain]'s. True once every photo has its place.
     */
    fun run(
        photos: List<Item>, again: Boolean, asTheyCome: Boolean,
        elsewhere: (ByteArray) -> Boolean = { false }, found: (List<Item>) -> Unit,
    ): Boolean {
        val memo = PhotoMemo.load(memoFile)
        val gone = memo.retain(photos, elsewhere)
        val fresh = photos.filter { memo[it] == null }
        if (fresh.isEmpty() && !gone && memo.complete && !again) return true
        memo.complete = false
        try {
            val similar = similar(memo, photos)
            fun regroup(): Boolean {
                val sets = similar.sets(memo.comparable(photos)) { gate.pass(stopped); stopped() }
                    ?: return false
                compared = similar.compared
                if (!stopped()) found(sets.flatMapIndexed { set, members ->
                    members.map { Item(it.path, it.size, it.time, set) }
                })
                return true
            }
            look(memo, fresh, if (asTheyCome) ::regroup else null)
            if (stopped() || !regroup()) return false
            memo.complete = true
            if (cache.isInitialized()) cache.value.compact(photos.map { it.path })
            return true
        } finally {
            memo.save(memoFile)
            if (cache.isInitialized()) cache.value.close()
        }
    }

    private fun look(memo: PhotoMemo, fresh: List<Item>, regroup: (() -> Boolean)?) {
        if (fresh.isEmpty()) return
        val next = AtomicInteger()
        val decoded = AtomicInteger()
        val workers = List(minOf(WORKERS, fresh.size)) {
            Thread({
                onThread()
                while (!stopped()) {
                    gate.pass(stopped)
                    val i = next.getAndIncrement()
                    if (i >= fresh.size || stopped()) break
                    val item = fresh[i]
                    // A print that is kept needs no decoding, and no turn.
                    val entry = cache.value.entry(item.path, item.size, item.time)
                        ?: Turns.take(Priority.PHOTOS, hurry = stopped) {
                            if (stopped()) null else decode(item)?.also { decoded.incrementAndGet() }
                        } ?: continue
                    memo.add(item, entry.summary)
                }
            }, "blitz-photos").apply { start() }
        }
        var grouped = System.nanoTime()
        var saved = grouped
        var cost = 0L
        var counted = 0
        val start = memo.count
        for (worker in workers) {
            while (worker.isAlive) {
                worker.join(JOIN_MILLIS)
                if (stopped()) continue
                val now = System.nanoTime()
                if (now - saved >= SAVE_MILLIS * 1_000_000) {
                    memo.save(memoFile)
                    saved = System.nanoTime()
                }
                if (regroup != null && memo.count - start > counted &&
                    now - grouped >= maxOf(REGROUP_MILLIS * 1_000_000, cost * REGROUP_SHARE)) {
                    counted = memo.count - start
                    regroup()
                    grouped = System.nanoTime()
                    cost = grouped - now
                }
            }
        }
        looked = decoded.get()
    }

    private fun decode(item: Item): PrintCache.Entry? =
        sight.look(item)?.let { cache.value.put(item.path, item.size, item.time, it.print) }

    private fun similar(memo: PhotoMemo, photos: List<Item>): Similar {
        val items by lazy { photos.associateBy { String(it.path, Charsets.ISO_8859_1) } }
        // Without a way to call it off, the work always runs, and its null is an answer.
        @Suppress("UNCHECKED_CAST")
        fun <T> turn(work: () -> T): T {
            gate.pass(stopped)
            return Turns.take(Priority.PHOTOS, hurry = stopped, work = work) as T
        }
        // A first comparison takes long: what it has made of pairs is written down on the way.
        var saved = System.nanoTime()
        return Similar(
            { photo ->
                val item = items[String(photo.path, Charsets.ISO_8859_1)]
                // Cleared by Android since it was made: made again, for this one only.
                val entry = cache.value.entry(photo.path, photo.size, photo.time)
                    ?: item?.let { turn { decode(it) } }
                entry?.let(cache.value::print)
            },
            { turn { sight.detail(it) } },
            { a, b -> turn { sight.identical(a, b, stopped) } },
            { a, b ->
                if (System.nanoTime() - saved >= SAVE_MILLIS * 1_000_000) {
                    memo.save(memoFile)
                    saved = System.nanoTime()
                }
                turn { Likeness.same(a, b) }
            },
            memo.verdicts,
            memo.twins,
        )
    }
}
