package app.blitzfiles.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Writes [file] whole or not at all, by way of one beside it. False if it couldn't be written;
 * what was there before then stays. With [sync] it is on storage before the old one gives way.
 * Needs no Android.
 */
fun writeWhole(file: File, sync: Boolean = false, write: (OutputStream) -> Unit): Boolean {
    val next = File(file.path + ".tmp")
    return try {
        FileOutputStream(next).use { stream ->
            val out = stream.buffered()
            write(out)
            out.flush()
            if (sync) stream.fd.sync()
        }
        next.renameTo(file).also { if (!it) next.delete() }
    } catch (e: IOException) {
        next.delete()
        false
    }
}
