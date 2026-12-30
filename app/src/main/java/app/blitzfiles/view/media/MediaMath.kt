package app.blitzfiles.view.media

/** The player's sums. Nothing here needs Android. */

private const val SECOND_MS = 1000
private const val MINUTE_S = 60
private const val HOUR_S = 3600

/** `3:07`, or `1:02:03` from an hour up. */
fun clock(ms: Int): String {
    val s = maxOf(0, ms) / SECOND_MS
    val seconds = (s % MINUTE_S).toString().padStart(2, '0')
    if (s < HOUR_S) return "${s / MINUTE_S}:$seconds"
    val minutes = (s % HOUR_S / MINUTE_S).toString().padStart(2, '0')
    return "${s / HOUR_S}:$minutes:$seconds"
}

/** The position a finger at [x] asks for, on a line from [left] to [right]. */
fun seekAt(x: Float, left: Float, right: Float, duration: Int): Int {
    if (right <= left || duration <= 0) return 0
    return (((x - left) / (right - left)).coerceIn(0f, 1f) * duration).toInt()
}

/** How much of the line is played, 0 to 1. */
fun played(position: Int, duration: Int) =
    if (duration <= 0) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)

/** [by] ms from [position], inside the file. An unknown length, 0, only holds the start. */
fun skipped(position: Int, by: Int, duration: Int): Int {
    val to = maxOf(0, position + by)
    return if (duration > 0) minOf(to, duration) else to
}

/** Which third of [width] a tap at [x] is in: -1 left, 0 middle, 1 right. */
fun third(x: Float, width: Int) = when {
    x < width / 3f -> -1
    x > width * 2 / 3f -> 1
    else -> 0
}

/** Rounding in a preview's size is not worth a bar of it showing, px. */
private const val FIT_SLACK = 2

/** The size a picture of [videoW] by [videoH] takes in a box, keeping its shape. */
fun fitted(boxW: Int, boxH: Int, videoW: Int, videoH: Int): Pair<Int, Int> {
    if (videoW <= 0 || videoH <= 0 || boxW <= 0 || boxH <= 0) return boxW to boxH
    var w = boxW
    var h = (boxW.toLong() * videoH / videoW).toInt()
    if (h > boxH) {
        h = boxH
        w = (boxH.toLong() * videoW / videoH).toInt()
    }
    return if (boxW - w <= FIT_SLACK && boxH - h <= FIT_SLACK) boxW to boxH else w to h
}

data class SeekTo(val ms: Int, val exact: Boolean)

/** Lets one seek be in flight; of those asked for meanwhile only the last is kept. */
class SeekGate {
    var busy = false
        private set
    private var next: SeekTo? = null

    /** What to send now, or null. */
    fun request(seek: SeekTo): SeekTo? {
        if (busy) {
            next = seek
            return null
        }
        busy = true
        return seek
    }

    /** The one in flight has finished. What to send now, or null. */
    fun done(): SeekTo? = next.also {
        next = null
        busy = it != null
    }

    fun reset() {
        busy = false
        next = null
    }
}

/** Holds the newest request only, between the thread that asks and the one that does. */
class Latest<T : Any> {
    private var value: T? = null

    /** Returns the request this one replaces before anyone took it, to be disposed of. */
    @Synchronized
    fun put(next: T): T? = value.also { value = next }

    @Synchronized
    fun take(): T? = value.also { value = null }
}
