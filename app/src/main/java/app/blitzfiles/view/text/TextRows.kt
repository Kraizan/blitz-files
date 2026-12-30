package app.blitzfiles.view.text

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The most rows one call to the engine returns. */
const val MAX_ROWS_PER_READ = 512

/** A row as the engine gives it: a line, a piece of a long one, or a table's record. */
class TextRow(
    val offset: Long,
    /** The logical line, from 0. */
    val line: Long,
    /** It carries on the row before it. */
    val continued: Boolean,
    /** One for plain text. */
    val cells: List<String>,
)

/** Reads the packed format of native/src/text.rs. */
fun decodeRows(packed: ByteArray): List<TextRow> {
    val data = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN)
    return List(data.getInt()) {
        val offset = data.getLong()
        val line = data.getLong()
        val continued = data.get().toInt() != 0
        val cells = List(data.getInt()) {
            val length = data.getInt()
            val cell = String(packed, data.position(), length, Charsets.UTF_8)
            data.position(data.position() + length)
            cell
        }
        TextRow(offset, line, continued, cells)
    }
}

/** The text of [rows] from character [from] of the first to [to] of the last, at most [most] long. */
fun joinRows(rows: List<TextRow>, from: Int, to: Int, most: Int): String {
    val out = StringBuilder()
    for ((i, row) in rows.withIndex()) {
        val text = row.cells.firstOrNull().orEmpty()
        if (i > 0 && !row.continued) out.append('\n')
        val start = if (i == 0) from.coerceIn(0, text.length) else 0
        val end = if (i == rows.lastIndex) to.coerceIn(start, text.length) else text.length
        out.append(text, start, end)
        if (out.length >= most) break
    }
    if (out.length > most) out.setLength(most)
    return out.toString()
}
