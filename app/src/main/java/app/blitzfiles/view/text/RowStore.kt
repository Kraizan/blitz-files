package app.blitzfiles.view.text

import app.blitzfiles.core.Work

/** Rows kept laid out. More than any screen and what is prepared around it. */
const val ROW_SLOTS = 512
/** The engine's limit on a table's columns (native/core/src/text/table.rs). */
const val MAX_COLUMNS = 256

/**
 * The rows near the screen, in a ring of slots, laid out off the main thread. All calls are on the
 * main thread, and nothing is allocated unless a row is missing.
 */
class RowStore(private val onRows: (List<PreparedRow>) -> Unit) {
    private val slots = arrayOfNulls<PreparedRow>(ROW_SLOTS)
    private var document: TextDocument? = null
    private var preparer: RowPreparer? = null
    private var busy = false
    private var wantFirst = 0L
    private var wantCount = 0
    /** A table's first record, which stays at the top. */
    var header: PreparedRow? = null
        private set

    val spec: TextStyleSpec? get() = preparer?.spec

    fun open(document: TextDocument?) {
        this.document = document
        slots.fill(null)
        header = null
        busy = false
        wantCount = 0
    }

    /** Rows laid out before stay until their new layout arrives. */
    fun restyle(spec: TextStyleSpec) {
        preparer = RowPreparer(spec)
    }

    fun slot(at: Int): PreparedRow? = slots[at]

    fun get(index: Long): PreparedRow? {
        val row = slots[(index % ROW_SLOTS).toInt()]
        return if (row != null && row.index == index) row else null
    }

    private fun fresh(index: Long) = get(index)?.generation == spec?.generation

    /** Has the [count] rows from [first] laid out, unless they are. The latest wish wins. */
    fun want(first: Long, count: Int) {
        wantFirst = first
        wantCount = minOf(count, ROW_SLOTS)
        if (!busy) load()
    }

    private fun load() {
        val document = document ?: return
        val preparer = preparer ?: return
        var from = -1L
        var to = -1L
        for (i in wantFirst until wantFirst + wantCount) {
            if (fresh(i)) continue
            if (from < 0) from = i
            to = i
        }
        val needsHeader = preparer.spec.table && header?.generation != preparer.spec.generation
        if (from < 0 && !needsHeader) return
        busy = true
        val count = if (from < 0) 0 else (to - from + 1).toInt()
        TextThreads.read.execute {
            if (document.isClosed) return@execute
            val top = if (needsHeader) {
                document.rows(0, 1).firstOrNull()?.let { preparer.prepare(0, it) }
            } else null
            val rows = if (count == 0) emptyList() else {
                document.rows(from, count).mapIndexed { i, row -> preparer.prepare(from + i, row) }
            }
            Work.main.post {
                if (this.document !== document) return@post
                busy = false
                if (top != null) header = top
                for (row in rows) slots[(row.index % ROW_SLOTS).toInt()] = row
                if (top == null && rows.isEmpty()) return@post
                onRows(if (top == null) rows else rows + top)
                // The wish may have moved on meanwhile.
                load()
            }
        }
    }
}
