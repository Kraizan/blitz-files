package app.blitzfiles.view.text

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The sizes a pinch goes between, sp. */
const val TEXT_SIZE_MIN = 10f
const val TEXT_SIZE_MAX = 32f
const val TEXT_SIZE_DEFAULT = 14f
/** Sizes go in steps, so that a pinch does not lay out for every pixel. */
private const val SIZE_STEP = 0.5f

fun textSizeFor(start: Float, scale: Float): Float =
    ((start * scale / SIZE_STEP).roundToInt() * SIZE_STEP).coerceIn(TEXT_SIZE_MIN, TEXT_SIZE_MAX)

/** How far down the handle stands, 0 to 1, when row [top] of [rows] is first and [page] fit. */
fun thumbAt(top: Long, rows: Long, page: Int): Float =
    if (rows <= page) 0f else (top.toDouble() / (rows - page)).toFloat().coerceIn(0f, 1f)

/** While lines are still being counted, the handle stands by position in the file. */
fun thumbAtOffset(offset: Long, length: Long): Float =
    if (length <= 0) 0f else (offset.toDouble() / length).toFloat().coerceIn(0f, 1f)

fun rowFor(at: Float, rows: Long, page: Int): Long =
    if (at >= 1f) maxOf(0, rows - 1) else (at.coerceAtLeast(0f) * maxOf(0, rows - page).toDouble()).roundToLong()

fun offsetFor(at: Float, length: Long): Long = (at.coerceIn(0f, 1f) * length.toDouble()).toLong()

/** Digits the line numbers need, never fewer than [least]. */
fun gutterDigits(lines: Long, least: Int = 3): Int = maxOf(least, lines.toString().length)
