package app.blitzfiles.view.pdf

import android.system.Os
import android.system.StructStat
import app.blitzfiles.core.openForReading

/** The app's side of a PDF file: only an ordinary one, read-only. Blocking. */
internal object PdfFiles {
    fun open(path: ByteArray) = openForReading(path)

    fun stat(path: ByteArray): StructStat? = open(path)?.use {
        try {
            Os.fstat(it.fileDescriptor)
        } catch (e: Exception) {
            null
        }
    }
}
