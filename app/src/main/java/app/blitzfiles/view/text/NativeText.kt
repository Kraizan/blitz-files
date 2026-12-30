package app.blitzfiles.view.text

/** The engine's text reader (native/src/text.rs). Every call reads storage: never on the main thread. */
object NativeText {
    const val NOT_TEXT = -10_000L
    const val SHAPE_LINES = 0
    const val SHAPE_CSV = 1
    const val SHAPE_TSV = 2

    const val INFO_ENCODING = 0
    /** The table's separator, or 0 for plain text. */
    const val INFO_SEPARATOR = 1
    const val INFO_ROWS = 2
    const val INFO_LINES = 3
    const val INFO_INDEXED = 4
    const val INFO_LENGTH = 5
    const val INFO_DONE = 6
    const val INFO_FIELDS = 7

    init {
        System.loadLibrary("blitz")
    }

    /** A handle above zero, or -errno, or [NOT_TEXT]. */
    external fun open(path: ByteArray, shape: Int): Long

    /** Counts the next part of the file. True when all of it is counted. */
    external fun indexStep(handle: Long): Boolean

    external fun info(handle: Long, out: LongArray)

    /** Packed rows, as [decodeRows] reads them, or null. */
    external fun rows(handle: Long, first: Long, count: Int): ByteArray?

    external fun rowAt(handle: Long, offset: Long): Long

    external fun close(handle: Long)
}
