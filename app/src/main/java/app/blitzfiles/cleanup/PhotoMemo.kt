package app.blitzfiles.cleanup

import app.blitzfiles.cleanup.Frames.readPath
import app.blitzfiles.cleanup.Frames.writePath
import app.blitzfiles.core.keyOf
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

private const val MAGIC = 0x424c4d02
/** Bounds on the file, far past any phone's photos: about 90 bytes a photo and 9 a pair. */
private const val MOST_PHOTOS = 100_000
private const val MOST_PAIRS = 500_000
private const val PHOTOS_A_FRAME = 500
private const val PAIRS_A_FRAME = 4_000
private const val SIMILAR = 0
private const val TWINS = 1

/**
 * What is remembered of the photos from one look to the next, so that only new and changed ones
 * are looked at and compared: of each what finds candidates, and what was made of each pair that
 * was compared, closely or byte for byte. A photo is its path, size and time, which stand for an
 * id here; one that changes gets a new id, and its pairs are forgotten. Safe on several threads.
 * Needs no Android.
 */
class PhotoMemo {
    class Known(
        val id: Int, val path: ByteArray, val size: Long, val time: Long,
        /** Null for a file that is not to be compared. */
        val summary: PrintCache.Summary?,
    )

    private val photos = HashMap<String, Known>()
    private var nextId = 0
    /** By [Similar.pair]: whether the second is like the first, and whether their bytes are one. */
    val verdicts = HashMap<Long, Boolean>()
    val twins = HashMap<Long, Boolean>()
    /** Whether the last look went through every photo and made sets of them. */
    var complete = false

    val count @Synchronized get() = photos.size

    @Synchronized
    operator fun get(item: Item): Known? =
        photos[keyOf(item.path)]?.takeIf { it.size == item.size && it.time == item.time }

    @Synchronized
    fun add(item: Item, summary: PrintCache.Summary?) {
        photos[keyOf(item.path)] = Known(nextId++, item.path, item.size, item.time, summary)
    }

    /**
     * Forgets the photos that are not among [items] as they were, unless [elsewhere] says that
     * their place wasn't looked through, as of a card that is out. Whether any was forgotten.
     */
    @Synchronized
    fun retain(items: List<Item>, elsewhere: (ByteArray) -> Boolean = { false }): Boolean {
        val there = items.associateBy { keyOf(it.path) }
        return photos.entries.removeAll { (key, known) ->
            val item = there[key]
            if (item == null) !elsewhere(known.path)
            else item.size != known.size || item.time != known.time
        }
    }

    /** Those of [items] that can be compared, as [Similar] takes them. */
    @Synchronized
    fun comparable(items: List<Item>): List<Photo> = items.mapNotNull { item ->
        val known = get(item) ?: return@mapNotNull null
        val it = known.summary ?: return@mapNotNull null
        Photo(known.id, known.path, known.size, known.time, it.width, it.height, it.hash, it.hash2,
            it.featureless, it.sharpness)
    }

    @Synchronized
    fun save(file: File): Boolean {
        val ids = photos.values.mapTo(HashSet()) { it.id }
        fun live(pair: Long) = (pair ushr 32).toInt() in ids && pair.toInt() in ids
        verdicts.keys.retainAll(::live)
        twins.keys.retainAll(::live)
        val parts = ArrayList<DataOutputStream.() -> Unit>()
        val done = complete
        val next = nextId
        parts.add {
            writeBoolean(done)
            writeInt(next)
        }
        for (chunk in photos.values.take(MOST_PHOTOS).chunked(PHOTOS_A_FRAME)) {
            parts.add {
                writeByte(0)
                writeInt(chunk.size)
                for (known in chunk) {
                    writeInt(known.id)
                    writePath(known.path)
                    writeLong(known.size)
                    writeLong(known.time)
                    val summary = known.summary
                    writeBoolean(summary != null)
                    if (summary != null) {
                        writeInt(summary.width)
                        writeInt(summary.height)
                        writeLong(summary.hash)
                        writeLong(summary.hash2)
                        writeBoolean(summary.featureless)
                        writeFloat(summary.sharpness)
                    }
                }
            }
        }
        var room = MOST_PAIRS
        for ((kind, map) in listOf(TWINS to twins, SIMILAR to verdicts)) {
            val taken = map.entries.take(room)
            room -= taken.size
            for (chunk in taken.chunked(PAIRS_A_FRAME)) {
                parts.add {
                    writeByte(1)
                    writeByte(kind)
                    writeInt(chunk.size)
                    for ((pair, same) in chunk) {
                        writeLong(pair)
                        writeBoolean(same)
                    }
                }
            }
        }
        return Frames.write(file, MAGIC, parts)
    }

    companion object {
        /** Empty if there is no file, or none that can be read. */
        fun load(file: File): PhotoMemo {
            val memo = PhotoMemo()
            val parts = Frames.read(file, MAGIC)
            val ids = HashSet<Int>()
            try {
                parts.firstOrNull()?.run {
                    memo.complete = readBoolean()
                    memo.nextId = readInt()
                } ?: return memo
                for (part in parts.drop(1)) part.run {
                    if (readByte().toInt() == 0) repeat(readInt()) {
                        val id = readInt()
                        val path = readPath()
                        val size = readLong()
                        val time = readLong()
                        val summary = if (!readBoolean()) null else PrintCache.Summary(
                            readInt(), readInt(), readLong(), readLong(), readBoolean(), readFloat())
                        memo.photos[keyOf(path)] = Known(id, path, size, time, summary)
                        memo.nextId = maxOf(memo.nextId, id + 1)
                        ids.add(id)
                    } else {
                        val map = if (readByte().toInt() == TWINS) memo.twins else memo.verdicts
                        repeat(readInt()) {
                            val pair = readLong()
                            val same = readBoolean()
                            if ((pair ushr 32).toInt() in ids && pair.toInt() in ids) map[pair] = same
                        }
                    }
                }
            } catch (e: IOException) {
                // What was read before stands; the rest is made again.
                memo.complete = false
            }
            return memo
        }
    }
}
