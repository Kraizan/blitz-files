package app.blitzfiles.cleanup

import app.blitzfiles.core.keyOf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.CRC32

/** Changes with anything that changes what a [Print] holds. */
private const val MAGIC = 0x424c5a01
private const val HEADER = 4L
/** A record's length and checksum, around what it holds. */
private const val FRAME = 8
private const val LARGEST_RECORD = 64 * 1024
/** How many fingerprints stay in memory. */
private const val KEPT = 2_000
/** The file is written anew once this many records, and more than are used, stand for nothing. */
private const val STALE = 500

/**
 * The fingerprints of photos, in one file, so that a second visit doesn't decode them again. In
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
        val stream = DataInputStream(java.io.FileInputStream(file).buffered())
        stream.use {
            it.readFully(ByteArray(HEADER.toInt()))
            var at = HEADER
            while (at + FRAME <= length) {
                val size = it.readInt()
                if (size <= 0 || size > LARGEST_RECORD || at + FRAME + size > length) break
                val body = ByteArray(size)
                val sum = try {
                    it.readFully(body)
                    it.readInt()
                } catch (e: EOFException) {
                    break
                }
                if (sum != checksum(body) || !index(body, at)) break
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

    private fun checksum(body: ByteArray) = CRC32().apply { update(body) }.value.toInt()

    private class Record(
        val key: String, val size: Long, val time: Long, val print: Print?,
    )

    private fun parse(body: ByteArray): Record? = try {
        val from = DataInputStream(ByteArrayInputStream(body))
        val path = ByteArray(from.readInt()).also(from::readFully)
        val size = from.readLong()
        val time = from.readLong()
        Record(keyOf(path), size, time, if (from.readBoolean()) Print.read(from) else null)
    } catch (e: IOException) {
        null
    } catch (e: NegativeArraySizeException) {
        null
    }

    private fun index(body: ByteArray, at: Long): Boolean {
        val record = parse(body) ?: return false
        val print = record.print
        entries[record.key] = Entry(record.size, record.time, at, print?.let {
            Summary(it.width, it.height, it.hash, it.hash2, it.featureless)
        })
        return true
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
            val size = from.readInt()
            if (size <= 0 || size > LARGEST_RECORD) return null
            val body = ByteArray(size).also(from::readFully)
            if (from.readInt() != checksum(body)) return null
            parse(body)?.print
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
            writeInt(path.size)
            write(path)
            writeLong(size)
            writeLong(time)
            writeBoolean(print != null)
            print?.write(this)
        }
        val at = end
        val entry = Entry(size, time, at, print?.let {
            Summary(it.width, it.height, it.hash, it.hash2, it.featureless)
        })
        entries[keyOf(path)] = entry
        // Held even when it can't be written, so that this visit still has it.
        val bytes = body.toByteArray()
        print?.let { kept[at] = it }
        try {
            data?.run {
                val frame = ByteArrayOutputStream(bytes.size + FRAME)
                DataOutputStream(frame).run {
                    writeInt(bytes.size)
                    write(bytes)
                    writeInt(checksum(bytes))
                }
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
        val next = File(file.path + ".new")
        try {
            next.outputStream().buffered().use { out ->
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
            close()
            if (!next.renameTo(file)) next.delete()
            entries.clear()
            kept.clear()
            records = 0
            end = HEADER
            open()
        } catch (e: IOException) {
            next.delete()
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
