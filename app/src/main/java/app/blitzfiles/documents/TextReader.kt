package app.blitzfiles.documents

import android.content.Context
import android.os.SystemClock
import app.blitzfiles.view.pdf.PdfDied
import app.blitzfiles.view.pdf.PdfFiles
import app.blitzfiles.view.pdf.PdfProtocol
import app.blitzfiles.view.pdf.PdfSession

/**
 * Reads the text of PDFs, one at a time, in an isolated process of its own. A file that was left
 * between two pages is gone on with when asked for again, while this and its process are kept.
 * [stop] may be called from any thread and ends that process at once.
 */
internal class TextReader(private val context: Context, private val kind: String) {
    /** [title] is null if it wasn't looked for, and empty if there is none. */
    class Reading(val status: Int, val pages: Array<String>, val title: String? = null)

    @Volatile
    var stopped = false
        private set
    @Volatile
    private var session: PdfSession? = null

    fun stop() {
        stopped = true
        session?.close()
    }

    fun close() {
        session?.close()
        session = null
        part = null
    }

    /** A file as far as it has been read. */
    private class Part(
        val path: ByteArray, val size: Long, val mtime: Long, val session: PdfSession,
        val count: Int,
    ) {
        val pages = ArrayList<String>()
        var next = 0
        var chars = 0
        var spentMs = 0L
    }

    private var part: Part? = null

    /**
     * What [path] holds, up to the limits. Null if it says nothing about the file: it was left,
     * as [left] asked between two pages, or stopped, or there was no process to read with.
     */
    fun read(path: ByteArray, size: Long, mtime: Long, left: () -> Boolean): Reading? {
        if (size > DocumentLimits.FILE_BYTES) return none(NativeDocs.FAILED)
        val process = process()
        val begun = part?.takeIf {
            it.session === process && it.size == size && it.mtime == mtime &&
                it.path.contentEquals(path)
        }
        if (stopped || left() || !process.connect()) return null
        part = null
        var reading = begun
        val from = SystemClock.elapsedRealtime()
        try {
            if (reading == null) {
                val file = PdfFiles.open(path) ?: return none(NativeDocs.FAILED)
                val (status, count) = file.use { process.openText(it, DocumentLimits.CALL_MS) }
                when (status) {
                    PdfProtocol.OK -> {}
                    PdfProtocol.NEEDS_PASSWORD, PdfProtocol.UNSUPPORTED ->
                        return none(NativeDocs.LOCKED)
                    else -> return none(NativeDocs.FAILED)
                }
                reading = Part(path, size, mtime, process, count)
            }
            while (reading.next < minOf(reading.count, DocumentLimits.PAGES)) {
                val spent = reading.spentMs + SystemClock.elapsedRealtime() - from
                val room = DocumentLimits.CHARS - reading.chars
                if (stopped) return null
                if (left()) {
                    reading.spentMs = spent
                    part = reading
                    return null
                }
                if (room <= 0 || spent > DocumentLimits.FILE_MS) break
                process.text(reading.next++, room, DocumentLimits.CALL_MS)?.let {
                    reading.chars += it.length
                    reading.pages.add(it)
                }
            }
        } catch (e: PdfDied) {
            if (stopped) return null
            // What was read before it died is kept, and its title is looked for another time.
            if (reading == null || reading.pages.isEmpty()) return none(NativeDocs.FAILED)
            return Reading(NativeDocs.READ, reading.pages.toTypedArray())
        }
        // The file is still open. Asked for last, so that dying here loses no text.
        val title = try {
            process.title(DocumentLimits.CALL_MS)
        } catch (e: PdfDied) {
            if (stopped) return null
            null
        }
        return Reading(NativeDocs.READ, reading.pages.toTypedArray(), title)
    }

    /**
     * The title alone, of a file read before titles were: "" if there is none or it can't be
     * had, and null if that says nothing about the file, as for [read].
     */
    fun title(path: ByteArray, size: Long, left: () -> Boolean): String? {
        if (size > DocumentLimits.FILE_BYTES) return ""
        val process = process()
        if (stopped || left() || !process.connect()) return null
        // Another file takes the place of one that was half read.
        part = null
        return try {
            val file = PdfFiles.open(path) ?: return ""
            val (status, count) = file.use { process.openText(it, DocumentLimits.CALL_MS) }
            if (status != PdfProtocol.OK || count == 0) "" else process.title(DocumentLimits.CALL_MS)
        } catch (e: PdfDied) {
            if (stopped) null else ""
        }
    }

    private fun process() = session?.takeUnless { it.lost } ?: PdfSession(context, kind).also {
        session = it
    }

    /** The text of one page of [path], or null. */
    fun page(path: ByteArray, page: Int): String? {
        val process = process()
        if (stopped || !process.connect()) return null
        val file = PdfFiles.open(path) ?: return null
        return try {
            val (status, count) = file.use { process.openText(it, DocumentLimits.CALL_MS) }
            if (status != PdfProtocol.OK || page >= count) null
            else process.text(page, PdfProtocol.MOST_PAGE_CHARS, DocumentLimits.CALL_MS)
        } catch (e: PdfDied) {
            null
        }
    }

    private fun none(status: Int) = Reading(status, emptyArray())
}
