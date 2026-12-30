package app.blitzfiles.view

import kotlin.math.abs
import kotlin.math.hypot

/** The part of the view's width that a swipe has to pass to turn without a fling. */
private const val TURN_AT = 0.4f
/** The part of the view's height that a drag down has to pass to close without a fling. */
private const val CLOSE_AT = 0.15f
/** How much a drag down shrinks the photo, for a whole view's height, and the least size. */
private const val CLOSE_SHRINK = 1f
private const val CLOSE_SMALLEST = 0.5f
/** How much of a swipe shows where there is no photo to go to. */
private const val NOTHING_THERE = 0.3f
/** How far under fitted a pinch can squeeze before it springs back. */
private const val SQUEEZE = 0.6f
/** A zoom this close to 1 counts as fitted. */
private const val FITTED = 1.01f
/** How far from an edge still counts as at it, pixels. */
private const val AT_EDGE = 1f
/** The speed of a finger is taken over about this long. */
private const val VELOCITY_NS = 80_000_000L
private const val SAMPLES = 8

/** What a lifted finger asks for. */
enum class Release {
    /** It never moved: a tap. */
    TAP,
    /** Nothing but to stay, or to settle back where it belongs. */
    SETTLE,
    NEXT, PREVIOUS,
    CLOSE,
    /** A zoomed photo goes on at [PhotoGestures.velocityX] and [PhotoGestures.velocityY]. */
    FLING,
}

enum class Gesture { NONE, UNDECIDED, PAN, PAGE, CLOSE, PINCH }

/**
 * What one or two fingers do to the photo on show: the one place that decides. It holds where
 * the photo is, and nothing here needs Android. [slop] is how far a finger moves before it is
 * a drag, pixels; [fling] the speed from which it is a fling, pixels a second.
 */
class PhotoGestures(private val slop: Float, private val fling: Float) {
    var camera = Camera(1f, 1f, 1f, 1f)
    var zoom = 1f
    var x = 0f
    var y = 0f
    /** How far the row of photos is swiped, pixels: less than 0 towards the next. */
    var page = 0f
    /** How far the photo is dragged towards closing. */
    var dragX = 0f
    var dragY = 0f
    var hasNext = false
    var hasPrevious = false

    var gesture = Gesture.NONE
        private set
    var velocityX = 0f
        private set
    var velocityY = 0f
        private set

    val zoomed get() = zoom > FITTED

    /** The photo's size while it is dragged towards closing. */
    val closeScale get() =
        maxOf(CLOSE_SMALLEST, 1f - maxOf(0f, dragY) / camera.viewHeight * CLOSE_SHRINK)

    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var startedAtStart = false
    private var startedAtEnd = false
    private val times = LongArray(SAMPLES)
    private val xs = FloatArray(SAMPLES)
    private val ys = FloatArray(SAMPLES)
    private var samples = 0

    /** Fitted, in the middle. */
    fun reset() {
        zoom = 1f
        x = 0f
        y = 0f
        dragX = 0f
        dragY = 0f
    }

    fun down(atX: Float, atY: Float, time: Long) {
        gesture = Gesture.UNDECIDED
        startX = atX
        startY = atY
        samples = 0
        from(atX, atY)
        sample(atX, atY, time)
    }

    /** One finger is left of two, at [atX]: it carries on from there without a jump. */
    fun from(atX: Float, atY: Float) {
        lastX = atX
        lastY = atY
        // Only a swipe that starts at an edge goes past it.
        val most = camera.mostX(zoom)
        startedAtStart = x >= most - AT_EDGE
        startedAtEnd = x <= -most + AT_EDGE
        if (gesture == Gesture.PINCH) {
            gesture = Gesture.PAN
            samples = 0
        }
    }

    fun move(atX: Float, atY: Float, time: Long) {
        if (gesture == Gesture.NONE || gesture == Gesture.PINCH) return
        sample(atX, atY, time)
        if (gesture == Gesture.UNDECIDED) {
            if (hypot(atX - startX, atY - startY) < slop) return
            gesture = decide(atX - startX, atY - startY)
        }
        val byX = atX - lastX
        val byY = atY - lastY
        lastX = atX
        lastY = atY
        when (gesture) {
            Gesture.PAN -> {
                x = camera.clampX(x + byX, zoom)
                y = camera.clampY(y + byY, zoom)
            }
            Gesture.PAGE -> page += byX
            Gesture.CLOSE -> {
                dragX += byX
                dragY += byY
            }
            else -> {}
        }
    }

    private fun decide(byX: Float, byY: Float): Gesture {
        // Taken hold of between two photos.
        if (page != 0f) return Gesture.PAGE
        val sideways = abs(byX) > abs(byY)
        if (zoomed) {
            val past = byX < 0 && startedAtEnd || byX > 0 && startedAtStart
            return if (sideways && past) Gesture.PAGE else Gesture.PAN
        }
        return when {
            sideways -> Gesture.PAGE
            byY > 0 -> Gesture.CLOSE
            else -> Gesture.PAN
        }
    }

    /** What is drawn of a swipe: held back where there is no photo to go to. */
    val shownPage get() =
        if (page < 0 && !hasNext || page > 0 && !hasPrevious) page * NOTHING_THERE else page

    /** A second finger is down, the two [span] apart around the focus. */
    fun pinchStart(focusX: Float, focusY: Float, span: Float) {
        if (gesture == Gesture.CLOSE) reset()
        gesture = Gesture.PINCH
        page = 0f
        lastX = focusX
        lastY = focusY
        lastSpan = span
    }

    fun pinch(focusX: Float, focusY: Float, span: Float) {
        if (gesture != Gesture.PINCH || span <= 0f || lastSpan <= 0f) return
        val next = (zoom * span / lastSpan).coerceIn(SQUEEZE, camera.most)
        // What was between the fingers stays between them, and moves as they do.
        x = camera.shiftAbout(focusX, camera.viewWidth / 2, x + focusX - lastX, zoom, next)
        y = camera.shiftAbout(focusY, camera.viewHeight / 2, y + focusY - lastY, zoom, next)
        zoom = next
        x = camera.clampX(x, zoom)
        y = camera.clampY(y, zoom)
        lastX = focusX
        lastY = focusY
        lastSpan = span
    }

    fun up(time: Long): Release {
        val was = gesture
        gesture = Gesture.NONE
        velocity(time)
        return when (was) {
            Gesture.UNDECIDED -> if (page == 0f) Release.TAP else turn()
            Gesture.PAGE -> turn()
            Gesture.CLOSE -> {
                val far = dragY > camera.viewHeight * CLOSE_AT && velocityY > -fling
                if (far || velocityY > fling && dragY > 0) Release.CLOSE else Release.SETTLE
            }
            Gesture.PAN ->
                if (zoomed && hypot(velocityX, velocityY) > fling) Release.FLING else Release.SETTLE
            else -> Release.SETTLE
        }
    }

    private fun turn(): Release {
        val far = camera.viewWidth * TURN_AT
        // A fling back the other way means to stay.
        return when {
            hasNext && page < 0 && (velocityX < -fling || page < -far && velocityX < fling) ->
                Release.NEXT
            hasPrevious && page > 0 && (velocityX > fling || page > far && velocityX > -fling) ->
                Release.PREVIOUS
            else -> Release.SETTLE
        }
    }

    private fun sample(atX: Float, atY: Float, time: Long) {
        val at = samples % SAMPLES
        times[at] = time
        xs[at] = atX
        ys[at] = atY
        samples++
    }

    /** From the oldest sample of the last moment to the newest. A finger held still has none. */
    private fun velocity(now: Long) {
        velocityX = 0f
        velocityY = 0f
        if (samples < 2) return
        val newest = (samples - 1) % SAMPLES
        if (now - times[newest] > VELOCITY_NS) return
        var oldest = newest
        for (back in 1 until minOf(samples, SAMPLES)) {
            val at = (samples - 1 - back) % SAMPLES
            if (times[newest] - times[at] > VELOCITY_NS) break
            oldest = at
        }
        val seconds = (times[newest] - times[oldest]) / 1e9f
        if (seconds <= 0f) return
        velocityX = (xs[newest] - xs[oldest]) / seconds
        velocityY = (ys[newest] - ys[oldest]) / seconds
    }
}
