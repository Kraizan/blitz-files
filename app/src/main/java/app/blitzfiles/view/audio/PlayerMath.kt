package app.blitzfiles.view.audio

/** What the player works out by itself. Nothing here needs Android. */

val SPEEDS = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 2f)

/** The speed a tap goes on to: the next one up, then round again. */
fun nextSpeed(now: Float) = SPEEDS.firstOrNull { it > now + 0.01f } ?: SPEEDS[0]

/** "1\u00d7", "1.25\u00d7". */
fun speedLabel(speed: Float) =
    (if (speed == speed.toInt().toFloat()) speed.toInt().toString() else speed.toString()) + "\u00d7"

/** The most files skipped one after another because they won't play. */
const val MOST_UNPLAYABLE = 3

/** Whether to go on after [inARow] files in a row, this one among them, wouldn't play. */
fun skipsOn(inARow: Int, hasNext: Boolean) = hasNext && inARow <= MOST_UNPLAYABLE
