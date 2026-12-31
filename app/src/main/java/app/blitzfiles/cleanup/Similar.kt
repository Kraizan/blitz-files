package app.blitzfiles.cleanup

/*
 * Photos into sets of almost the same ones. Every photo is compared with the first of a set in
 * [BEST_FIRST] order, never with another member, so that a set can't drift through a chain of
 * small differences. Which member is shown as the best is [bestFirst]'s. Needs no Android.
 */

/** The bits of both hashes, 128 together, that may differ between photos worth comparing. */
internal const val HASH_RADIUS = 36
/**
 * Candidates share a run of this many bits, so not all pairs are compared. Any two within
 * [BANDS] - 1 bits do; further apart, most still do.
 */
private const val BAND_BITS = 8
private const val BANDS = 128 / BAND_BITS
private const val BUCKETS = 1 shl BAND_BITS

private val MESSENGER_FOLDERS = listOf("whatsapp", "telegram", "/messenger/", "/signal/")
private val MESSENGER_NAME = Regex("(?i)(img|photo)[-_].*-wa\\d+.*")

/** One photo, as far as it must stay in memory; its [Print] is read when it is compared. */
class Photo(
    /** Which fingerprint is its, to the one who reads them. */
    val id: Int,
    val path: ByteArray,
    val size: Long,
    val time: Long,
    val width: Int,
    val height: Int,
    val hash: Long,
    val hash2: Long,
    val featureless: Boolean,
    val sharpness: Float = 0f,
) {
    val pixels get() = width.toLong() * height

    /** A copy that a messaging app made or keeps. */
    val messenger = String(path, Charsets.ISO_8859_1).let { text ->
        val lower = text.lowercase()
        MESSENGER_FOLDERS.any { it in lower } || MESSENGER_NAME.matches(text.substringAfterLast('/'))
    }
}

/** The most pixels, then the largest file, then the original over a messenger's copy. */
internal val BEST_FIRST = Comparator<Photo> { a, b ->
    var order = b.pixels.compareTo(a.pixels)
    if (order == 0) order = b.size.compareTo(a.size)
    if (order == 0) order = a.messenger.compareTo(b.messenger)
    if (order == 0) order = a.time.compareTo(b.time)
    if (order == 0) order = comparePaths(a.path, b.path)
    order
}

/** A photo this close to the sharpest, as a share of its score, is as sharp: the rest is noise. */
private const val AS_SHARP = 0.85f

/**
 * A set in the order it is offered: the most pixels, then the sharpest, then as [BEST_FIRST].
 * Scores are first put into ranks, each headed by the sharpest not yet ranked, so that near ones
 * tie and the order stays transitive, which "within so much of each other" would not be.
 */
internal fun bestFirst(set: List<Photo>): List<Photo> {
    val ranks = HashMap<Photo, Int>()
    var head = set[0]
    var rank = 0
    for (photo in set.sortedWith(compareByDescending<Photo> { it.pixels }
        .thenByDescending { it.sharpness })) {
        if (ranks.isEmpty() || photo.pixels != head.pixels ||
            photo.sharpness < head.sharpness * AS_SHARP
        ) {
            head = photo
            rank++
        }
        ranks[photo] = rank
    }
    return set.sortedWith { a, b ->
        val order = ranks.getValue(a).compareTo(ranks.getValue(b))
        if (order != 0) order else BEST_FIRST.compare(a, b)
    }
}

private fun comparePaths(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        if (a[i] != b[i]) return (a[i].toInt() and 255) - (b[i].toInt() and 255)
    }
    return a.size - b.size
}

/**
 * Keeps what it has compared, in [verdicts] and [twins], so that sets can be made again and again
 * as more photos are looked at, or on a later visit. The sets depend only on the photos, never on
 * what was remembered. One thread.
 */
class Similar(
    private val print: (Photo) -> Print?,
    /** Read only for text and paper that look the same, which it then decides. */
    private val detail: (Photo) -> Detail?,
    /**
     * Whether two files of one size hold the same bytes. Those are duplicates, not similar.
     * Null if that couldn't be told.
     */
    private val identical: (Photo, Photo) -> Boolean?,
    private val same: (Print, Print) -> Boolean = Likeness::same,
    private val verdicts: MutableMap<Long, Boolean> = HashMap(),
    private val twins: MutableMap<Long, Boolean> = HashMap(),
) {
    /** Pairs that couldn't be judged: not alike for now, and not remembered. */
    private val unsure = HashSet<Long>()

    /** Pairs that were looked at closely, for the tests. */
    var compared = 0
        private set

    private fun pair(a: Photo, b: Photo) = (a.id.toLong() shl 32) or b.id.toLong()

    private fun matches(best: Photo, other: Photo): Boolean {
        val key = pair(best, other)
        verdicts[key]?.let { return it }
        if (key in unsure) return false
        compared++
        val found = judge(best, other)
        if (found == null) unsure.add(key) else verdicts[key] = found
        return found == true
    }

    private fun judge(best: Photo, other: Photo): Boolean? {
        val first = print(best) ?: return null
        val second = print(other) ?: return null
        if (!same(first, second)) return false
        if (!first.strict && !second.strict) return true
        return Likeness.sameText(detail(best) ?: return null, detail(other) ?: return null)
    }

    private fun twin(a: Photo, b: Photo): Boolean {
        val key = pair(a, b)
        twins[key]?.let { return it }
        val found = identical(a, b) ?: return false
        twins[key] = found
        return found
    }

    /**
     * The sets of two or more, best first, those that would free the most first. Null if
     * [stopped]. Of identical files only the newest takes part.
     */
    fun sets(photos: List<Photo>, stopped: () -> Boolean = { false }): List<List<Photo>>? {
        val order = photos.filter { !it.featureless }.sortedWith(BEST_FIRST)
        val leaders = ArrayList<Photo>()
        val members = ArrayList<ArrayList<Photo>>()
        val bands = Array(BANDS) { arrayOfNulls<IntList>(BUCKETS) }
        var seen = IntArray(order.size)
        val near = ArrayList<Long>()
        order.forEachIndexed { at, photo ->
            if (stopped()) return null
            near.clear()
            for (band in 0 until BANDS) {
                val list = bands[band][bucket(photo, band)] ?: continue
                for (i in 0 until list.size) {
                    val leader = list[i]
                    if (seen[leader] == at + 1) continue
                    seen[leader] = at + 1
                    val other = leaders[leader]
                    val distance = java.lang.Long.bitCount(photo.hash xor other.hash) +
                        java.lang.Long.bitCount(photo.hash2 xor other.hash2)
                    if (distance <= HASH_RADIUS) near.add((distance.toLong() shl 32) or leader.toLong())
                }
            }
            near.sort()
            val joined = near.firstOrNull { matches(leaders[it.toInt()], photo) }?.toInt()
            if (joined != null) {
                members[joined].add(photo)
            } else {
                val leader = leaders.size
                leaders.add(photo)
                members.add(arrayListOf(photo))
                for (band in 0 until BANDS) {
                    val key = bucket(photo, band)
                    (bands[band][key] ?: IntList().also { bands[band][key] = it }).add(leader)
                }
            }
        }
        return members.filter { it.size > 1 }.map(::withoutTwins).filter { it.size > 1 }
            .map(::bestFirst)
            .sortedWith { a, b ->
                val order2 = spare(b).compareTo(spare(a))
                if (order2 != 0) order2 else comparePaths(a[0].path, b[0].path)
            }
    }

    private fun spare(set: List<Photo>): Long {
        var sum = 0L
        for (i in 1 until set.size) sum += set[i].size
        return sum
    }

    /** Of files with the same bytes the newest stands for all, where the first of them stood. */
    private fun withoutTwins(set: List<Photo>): List<Photo> {
        val kept = ArrayList<Photo>(set.size)
        for (photo in set) {
            val at = kept.indexOfFirst { it.size == photo.size && twin(it, photo) }
            if (at < 0) kept.add(photo) else if (photo.time > kept[at].time) kept[at] = photo
        }
        return kept
    }

    private fun bucket(photo: Photo, band: Int): Int {
        val bits = if (band < BANDS / 2) photo.hash else photo.hash2
        return (bits ushr (band % (BANDS / 2) * BAND_BITS)).toInt() and (BUCKETS - 1)
    }

    private class IntList {
        private var values = IntArray(4)
        var size = 0
            private set

        fun add(value: Int) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }

        operator fun get(i: Int) = values[i]
    }
}

/** The long side a photo is decoded to at least before its [Print] is made. */
internal const val DECODE_SIDE = 512
/** Sides shorter than this make a picture too small to be worth a look. */
internal const val LEAST_SIDE = 200

/** The power of two to decode by, so that the long side stays at least [least]. */
internal fun sampleFor(width: Int, height: Int, least: Int = DECODE_SIDE): Int {
    var sample = 1
    while (maxOf(width, height) / (sample * 2) >= least) sample *= 2
    return sample
}
