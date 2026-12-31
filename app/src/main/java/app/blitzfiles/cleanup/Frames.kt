package app.blitzfiles.cleanup

import app.blitzfiles.core.writeWhole
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32

/** A frame's length and checksum, around what it holds. */
internal const val FRAME = 8
/** A file larger than this isn't one of ours: nothing kept here comes near it. */
private const val LARGEST_FILE = 32L * 1024 * 1024

/**
 * A file of checked parts, written whole or not at all. One that is damaged is read as far as it
 * is sound; one of another [magic], such as an older one, not at all. Needs no Android.
 */
object Frames {
    fun read(file: File, magic: Int): List<DataInputStream> {
        val bytes = try {
            if (file.length() > LARGEST_FILE) return emptyList()
            file.readBytes()
        } catch (e: IOException) {
            return emptyList()
        }
        val from = DataInputStream(ByteArrayInputStream(bytes))
        val parts = ArrayList<DataInputStream>()
        try {
            if (from.readInt() != magic) return parts
            while (true) {
                val size = from.readInt()
                if (size < 0 || size > from.available()) break
                val body = ByteArray(size).also(from::readFully)
                if (from.readInt() != checksum(body)) break
                parts.add(DataInputStream(ByteArrayInputStream(body)))
            }
        } catch (e: IOException) {
            // The end, or a frame cut short.
        }
        return parts
    }

    /** False if it couldn't be written; what was there before then stays. */
    fun write(file: File, magic: Int, parts: List<DataOutputStream.() -> Unit>): Boolean {
        file.parentFile?.mkdirs()
        return writeWhole(file, sync = true) { stream ->
            val out = DataOutputStream(stream)
            out.writeInt(magic)
            for (part in parts) {
                val body = ByteArrayOutputStream()
                DataOutputStream(body).part()
                out.writeFrame(body.toByteArray())
            }
        }
    }

    /** [body] between its length and its checksum. */
    fun DataOutputStream.writeFrame(body: ByteArray) {
        writeInt(body.size)
        write(body)
        writeInt(checksum(body))
    }

    fun checksum(body: ByteArray, size: Int = body.size) =
        CRC32().apply { update(body, 0, size) }.value.toInt()

    fun DataOutputStream.writePath(path: ByteArray) {
        writeInt(path.size)
        write(path)
    }

    fun DataInputStream.readPath(): ByteArray {
        val size = readInt()
        if (size < 0 || size > available()) throw IOException("damaged")
        return ByteArray(size).also(::readFully)
    }
}
