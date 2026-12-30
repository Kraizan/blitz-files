package app.blitzfiles.view.text

/** How high each row is, or is taken to be until it is laid out. */
fun interface RowHeights {
    fun height(row: Long): Int
}

/**
 * Where the reader is: the first row on screen and how much of it is above the top. Heights are
 * only asked for near there, so the size of the file does not matter.
 */
class TextPlace(private val heights: RowHeights) {
    /** The first row that scrolls; a table's header does not. */
    var start = 0L
    var count = 0L
    var row = 0L
        private set
    var offset = 0f
        private set

    fun reset() {
        start = 0
        count = 0
        row = 0
        offset = 0f
    }

    /** Puts row [row] so that [offset] of it is above the top. */
    fun put(row: Long, offset: Float, viewport: Int) {
        this.row = row
        this.offset = offset
        settle(viewport)
    }

    /** False if that was already the end. */
    fun scrollBy(dy: Float, viewport: Int): Boolean {
        val wasRow = row
        val wasOffset = offset
        offset += dy
        settle(viewport)
        return row != wasRow || offset != wasOffset
    }

    fun settle(viewport: Int) {
        if (count <= start) {
            row = start
            offset = 0f
            return
        }
        row = row.coerceIn(start, count - 1)
        walkUp()
        while (row < count - 1 && offset >= heights.height(row)) {
            offset -= heights.height(row)
            row++
        }
        // Not past the end.
        var below = -offset
        var i = row
        while (i < count && below < viewport) {
            below += heights.height(i)
            i++
        }
        if (below < viewport) {
            offset -= viewport - below
            walkUp()
        }
    }

    private fun walkUp() {
        while (offset < 0 && row > start) {
            row--
            offset += heights.height(row)
        }
        if (offset < 0) offset = 0f
    }
}
