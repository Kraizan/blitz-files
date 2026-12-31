package app.blitzfiles.search

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.LruCache
import app.blitzfiles.core.Line
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Work
import app.blitzfiles.documents.TextReader
import app.blitzfiles.view.pdf.PdfFiles

private const val KEPT = 64

/**
 * Reads the line with the word for results found inside files, only for the rows on screen. The
 * app keeps no text, so the page is read again, in an isolated process.
 */
internal class ResultLines(
    private val context: Context, private val arrived: (Listing, position: Int) -> Unit,
) {
    private val handler by lazy {
        val thread = HandlerThread("blitz-lines", Process.THREAD_PRIORITY_DEFAULT)
        thread.start()
        Handler(thread.looper)
    }
    private var reader: TextReader? = null
    private val kept = LruCache<String, Line>(KEPT)

    /** Rows [first] to [last] of [listing] are on screen. Main thread. */
    fun want(listing: Listing, first: Int, last: Int) {
        val inside = listing.inside ?: return
        val from = maxOf(first, inside.from)
        val to = minOf(last, listing.list.count - 1)
        if (from > to) return
        handler.removeCallbacksAndMessages(null)
        for (i in from..to) {
            val k = i - inside.from
            if (inside.lines.get(k) != null) continue
            val reading = reader ?: TextReader(context.applicationContext, "lines").also {
                reader = it
            }
            handler.post { read(reading, listing, i, k) }
        }
    }

    /** Search is over: ends the reading process. */
    fun close() {
        val open = reader ?: return
        reader = null
        handler.removeCallbacksAndMessages(null)
        open.stop()
    }

    private fun read(reading: TextReader, listing: Listing, position: Int, k: Int) {
        val inside = listing.inside ?: return
        val path = listing.path(position)
        val page = inside.pages[k]
        val term = inside.terms[k]
        // A changed file has another size or time.
        val stat = PdfFiles.stat(path) ?: return
        val key = "${String(path, Charsets.ISO_8859_1)}\u0000${stat.st_mtime}\u0000$page\u0000$term"
        val line = kept.get(key) ?: run {
            val start = Perf.now()
            val text = reading.page(path, page) ?: return
            Perf.log("resultLine ms=${Perf.ms(start)}")
            excerpt(text, term, page)?.also { kept.put(key, it) } ?: return
        }
        Work.main.post {
            inside.lines.set(k, line)
            arrived(listing, position)
        }
    }
}
