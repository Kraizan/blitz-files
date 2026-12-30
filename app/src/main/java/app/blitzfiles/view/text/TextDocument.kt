package app.blitzfiles.view.text

/** What is known about an open file so far. */
class TextInfo(
    val encoding: Int,
    val table: Boolean,
    val rows: Long,
    val lines: Long,
    val indexed: Long,
    val length: Long,
    val done: Boolean,
)

/** One open file in the engine. Every call but [isClosed] reads storage. */
class TextDocument private constructor(private val handle: Long) {
    @Volatile
    var isClosed = false
        private set

    fun info(): TextInfo {
        val out = LongArray(NativeText.INFO_FIELDS)
        NativeText.info(handle, out)
        return TextInfo(
            out[NativeText.INFO_ENCODING].toInt(), out[NativeText.INFO_SEPARATOR] != 0L,
            out[NativeText.INFO_ROWS], out[NativeText.INFO_LINES], out[NativeText.INFO_INDEXED],
            out[NativeText.INFO_LENGTH], out[NativeText.INFO_DONE] != 0L)
    }

    fun indexStep(): Boolean = NativeText.indexStep(handle)

    fun rows(first: Long, count: Int): List<TextRow> =
        NativeText.rows(handle, first, count)?.let(::decodeRows).orEmpty()

    fun rowAt(offset: Long): Long = NativeText.rowAt(handle, offset)

    fun close() {
        isClosed = true
        NativeText.close(handle)
    }

    /** A document, or the engine's code for why there is none. */
    class Opened(val document: TextDocument?, val error: Long)

    companion object {
        fun open(path: ByteArray, shape: Int): Opened {
            val handle = NativeText.open(path, shape)
            return if (handle > 0) Opened(TextDocument(handle), 0) else Opened(null, handle)
        }
    }
}
