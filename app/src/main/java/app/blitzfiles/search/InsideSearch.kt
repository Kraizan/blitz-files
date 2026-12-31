package app.blitzfiles.search

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import app.blitzfiles.documents.Documents
import app.blitzfiles.documents.NativeDocs

/** The most results found inside files. */
private const val INSIDE_LIMIT = 100

/**
 * Looks inside PDFs, after the names and never ahead of them: its thread is behind name search,
 * which each key waits for.
 */
internal class InsideSearch(private val context: Context) {
    private val thread by lazy {
        val thread = HandlerThread("blitz-inside", Process.THREAD_PRIORITY_DEFAULT)
        thread.start()
        Handler(thread.looper)
    }

    fun post(work: () -> Unit) {
        thread.post(work)
    }

    /** Whether a search for [text] under [chosen] has anything to find inside files. */
    fun wanted(text: String, chosen: SearchFilters) =
        Documents.searching(context) && !isBlank(text) &&
            (chosen.types == 0 || chosen.has(Kind.PDF) || chosen.has(Kind.DOCUMENTS))

    /** Blocking. [paths], [bounds] and [order] are as name search takes them. */
    fun find(
        text: String, ticket: Int, types: Int, paths: ByteArray, bounds: LongArray, order: Int,
    ): InsideHits {
        Documents.open(context)
        return InsideHits.parse(NativeDocs.search(
            text.toByteArray(), INSIDE_LIMIT, ticket, types, paths, bounds, order))
    }
}
