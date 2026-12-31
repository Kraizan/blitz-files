package app.blitzfiles.cleanup

import app.blitzfiles.core.writeWhole
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** A record: a hash of the path, and when, in seconds. */
private const val RECORD = 16
/** 64 KiB; then only the newer half is kept. */
internal const val MOST_OPENED = 4_096
/** An opening older than this says no more about a file. */
internal const val YEAR_SECONDS = 365 * SECONDS_A_DAY

/** When files were opened, one record after another. Off the main thread. Needs no Android. */
class OpenedLog(private val file: File) {
    fun note(path: ByteArray, now: Long) {
        try {
            file.parentFile?.mkdirs()
            val length = file.length()
            // One cut short would put all that follow out of step.
            if (length % RECORD != 0L) RandomAccessFile(file, "rw").use {
                it.setLength(length - length % RECORD)
            }
            // In one write, so that another process's lands beside it and not inside.
            FileOutputStream(file, true).use {
                it.write(ByteBuffer.allocate(RECORD).putLong(hash(path)).putLong(now).array())
            }
            if (file.length() > MOST_OPENED.toLong() * RECORD) trim(now)
        } catch (e: IOException) {
            // The file then counts as not opened.
        }
    }

    /** Whether a path was opened within the year before [now]. */
    fun openedSince(now: Long): (ByteArray) -> Boolean {
        val recent = HashSet<Long>()
        read { hash, time -> if (time > now - YEAR_SECONDS) recent.add(hash) }
        return { recent.isNotEmpty() && hash(it) in recent }
    }

    private fun read(each: (Long, Long) -> Unit) {
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            return
        }
        val from = ByteBuffer.wrap(bytes)
        while (from.remaining() >= RECORD) each(from.long, from.long)
    }

    private fun trim(now: Long) {
        val last = LinkedHashMap<Long, Long>()
        read { hash, time ->
            last.remove(hash)
            if (time > now - YEAR_SECONDS) last[hash] = time
        }
        val kept = last.entries.toList().takeLast(MOST_OPENED / 2)
        val out = ByteBuffer.allocate(kept.size * RECORD)
        for ((hash, time) in kept) out.putLong(hash).putLong(time)
        writeWhole(file) { it.write(out.array()) }
    }

    /** FNV-1a: two paths of one hash are next to unheard of, and cost only a file not offered. */
    private fun hash(path: ByteArray): Long {
        var hash = -0x340d631b7bdddcdbL
        for (byte in path) hash = (hash xor (byte.toLong() and 255)) * 0x100000001b3L
        return hash
    }
}
