package app.blitzfiles.documents

import android.content.Context
import app.blitzfiles.core.Prefs
import app.blitzfiles.external.Modes
import app.blitzfiles.view.pdf.pdfTextAvailable
import java.io.File

/** Where the index of documents is, whether PDFs are read, and how far that has got. */
object Documents {
    /** Private to the app and never backed up. */
    private fun dir(context: Context) =
        File(context.noBackupFilesDir, "docs").absolutePath.toByteArray()

    /** This phone can give a PDF's text. */
    val available by lazy { pdfTextAvailable() }

    /** PDFs are read and searched. */
    fun searching(context: Context) = available && Prefs.searchInPdfs(context)

    /** Off the main thread. */
    fun open(context: Context) {
        // Another app's request runs in a process of its own, which only reads.
        NativeDocs.open(dir(context), !Modes.active)
    }

    /** The list of documents has changed since [than] was written. */
    fun changedSince(context: Context, than: File) =
        File(context.noBackupFilesDir, "docs/docs.dir").lastModified() > than.lastModified()

    fun clear(context: Context) {
        NativeDocs.clear(dir(context))
    }

    class Progress(val pdfs: Int, val ready: Int, val pending: Int, val bytes: Long)

    /** Off the main thread. */
    fun progress(context: Context): Progress {
        open(context)
        val out = LongArray(6)
        NativeDocs.stats(out)
        return Progress(out[0].toInt(), out[1].toInt(), out[2].toInt(), out[4])
    }
}
