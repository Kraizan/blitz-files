package app.blitzfiles.cleanup

import app.blitzfiles.cleanup.Frames.checksum
import app.blitzfiles.cleanup.Frames.writeFrame
import app.blitzfiles.cleanup.Frames.writePath
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.writeWhole
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/** Changes with anything that changes what a [Print] holds. */
private const val MAGIC = 0x424c5a02
private const val HEADER = 4L
private const val LARGEST_RECORD = 64 * 1024
/** Read at a time while the file is indexed. */
private const val READ_AHEAD = 64 * 1024
/** How many fingerprints stay in memory. */
private const val KEPT = 2_000
/** The file is written anew once this many records, and more than are used, stand for nothing. */
private const val STALE = 500

/**
 * The fingerprints of photos, in one file, so that none is decoded twice. It stays among what
 * Android may clear: it is large, and what a visit needs is kept by [PhotoMemo]. In
 * memory is only where each stands, and what finding candidates needs. A file that is damaged is
 * kept as far as it is sound, and the rest is made again. Safe on several threads. Needs no
 * Android.
 */
class PrintCache(private val file: File) {
    /** What is known of one file without reading its print. */
    class Entry(
        val size: Long, val time: Long, internal val at: Long,
        /** Null for a file that was looked at and is not to be compared. */
        val summary: Summary?,
    )

    class Summary(
        val width: Int, val height: Int, val hash: Long, val hash2: Long, val featureless: Boolean,
        val sharpness: Float = 0f,
    )

    private val entries = HashMap<String, Entry>()
    private val kept = object : LinkedHashMap<Long, Print>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Print>?) = size > KEPT
    }
    private var data: RandomAccessFile? = null
    private var end = HEADER
    private var records = 0

    init {
        try {
            open()
        } catch (e: IOException) {
            // Without a file, everything is made again each time.
            data = null
        }
    }

    private fun open() {
        file.parentFile?.mkdirs()
        val opened = RandomAccessFile(file, "rw")
        data = opened
        if (opened.length() < HEADER || opened.readInt() != MAGIC) return clear(opened)
        val length = opened.length()
        DataInputStream(java.io.FileInputStream(file).buffered(READ_AHEAD)).use {
            it.readFully(ByteArray(HEADER.toInt()))
            var at = HEADER
            // One room for every record: only what finds candidates is taken out of each.
            var body = ByteArray(4096)
            while (at + FRAME <= length) {
                val size = it.readInt()
                if (size <= 0 || size > LARGEST_RECORD || at + FRAME + size > length) break
                if (size > body.size) body = ByteArray(size)
                val sum = try {
                    it.readFully(body, 0, size)
                    it.readInt()
                } catch (e: EOFException) {
                    break
                }
                if (sum != checksum(body, size) || !index(body, size, at)) break
                at += FRAME + size
                records++
            }
            end = at
        }
        if (end < length) opened.setLength(end)
    }

    private fun clear(opened: RandomAccessFile) {
        entries.clear()
        kept.clear()
        records = 0
        end = HEADER
        opened.setLength(0)
        opened.seek(0)
        opened.writeInt(MAGIC)
    }

    /** Notes where the record in [body] stands, without making its print. */
    private fun index(body: ByteArray, size: Int, at: Long): Boolean {
        return try {
            val from = ByteBuffer.wrap(body, 0, size)
            val path = ByteArray(from.int.also { if (it < 0 || it > size) return false })
            from.get(path)
            val fileSize = from.long
            val time = from.long
            // As [Print.write] has it.
            val summary = if (from.get().toInt() == 0) null else {
                val width = from.int
                val height = from.int
                val hash = from.long
                val hash2 = from.long
                val featureless = from.get().toInt() and 1 != 0
                from.position(from.position() + GREY * GREY + COLOUR * COLOUR * 3)
                Summary(width, height, hash, hash2, featureless, from.float)
            }
            entries[keyOf(path)] = Entry(fileSize, time, at, summary)
            true
        } catch (e: BufferUnderflowException) {
            false
        } catch (e: IllegalArgumentException) {
            // A record too short to skip through.
            false
        }
    }

    private fun parse(body: ByteArray): Print? = try {
        val from = DataInputStream(ByteArrayInputStream(body))
        from.skipBytes(from.readInt() + 16)
        if (from.readBoolean()) Print.read(from) else null
    } catch (e: IOException) {
        null
    }

    /** What is known of the file at [path], unless it has changed since. */
    @Synchronized
    fun entry(path: ByteArray, size: Long, time: Long): Entry? =
        entries[keyOf(path)]?.takeIf { it.size == size && it.time == time }

    @Synchronized
    fun print(entry: Entry): Print? {
        kept[entry.at]?.let { return it }
        val from = data ?: return null
        val print = try {
            from.seek(entry.at)
            // In two reads: RandomAccessFile.readInt asks the system for one byte at a time.
            val head = ByteArray(4).also(from::readFully)
            val size = ByteBuffer.wrap(head).int
            if (size <= 0 || size > LARGEST_RECORD) return null
            val rest = ByteArray(size + 4).also(from::readFully)
            val body = rest.copyOf(size)
            if (ByteBuffer.wrap(rest, size, 4).int != checksum(body)) return null
            parse(body)
        } catch (e: IOException) {
            null
        }
        print?.let { kept[entry.at] = it }
        return print
    }

    /** Notes the fingerprint of the file at [path], or with null that it has none. */
    @Synchronized
    fun put(path: ByteArray, size: Long, time: Long, print: Print?): Entry {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).run {
            writePath(path)
            writeLong(size)
            writeLong(time)
            writeBoolean(print != null)
            print?.write(this)
        }
        val at = end
        val entry = Entry(size, time, at, print?.let {
            Summary(it.width, it.height, it.hash, it.hash2, it.featureless, it.sharpness)
        })
        entries[keyOf(path)] = entry
        // Held even when it can't be written, so that this visit still has it.
        val bytes = body.toByteArray()
        print?.let { kept[at] = it }
        try {
            data?.run {
                val frame = ByteArrayOutputStream(bytes.size + FRAME)
                DataOutputStream(frame).writeFrame(bytes)
                seek(at)
                write(frame.toByteArray())
            }
        } catch (e: IOException) {
            // A full disk: what was half written is dropped when next opened.
        }
        end = at + FRAME + bytes.size
        records++
        return entry
    }

    /**
     * After every photo has been looked at: forgets files that aren't among [paths], if enough of
     * the file stands for nothing.
     */
    @Synchronized
    fun compact(paths: List<ByteArray>) {
        val wanted = paths.mapTo(HashSet(), ::keyOf)
        val live = entries.keys.count { it in wanted }
        val dead = records - live
        if (dead < STALE || dead < live) return
        val from = data ?: return
        val written = writeWhole(file) { out ->
            val to = DataOutputStream(out)
            to.writeInt(MAGIC)
            for ((key, entry) in entries) {
                if (key !in wanted) continue
                from.seek(entry.at)
                val size = from.readInt()
                val body = ByteArray(size).also(from::readFully)
                to.writeInt(size)
                to.write(body)
                to.writeInt(from.readInt())
            }
        }
        if (!written) return
        try {
            close()
            entries.clear()
            kept.clear()
            records = 0
            end = HEADER
            open()
        } catch (e: IOException) {
            // Read again next time.
        }
    }

    @Synchronized
    fun close() {
        try {
            data?.close()
        } catch (e: IOException) {
            // Nothing to be done.
        }
        data = null
    }
}
