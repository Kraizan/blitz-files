package app.blitzfiles.core

import android.app.Activity
import android.view.Choreographer
import android.view.MotionEvent

/** How long after the last input the high rate is kept. */
private const val HOLD_MS = 1000L

/**
 * Asks the screen for its highest rate while the app is being used, so that a tap or a letter does
 * not wait for a slow screen's next frame, and lets go a second later. A window preference rather
 * than a view's frame rate category: that only counts in frames the view draws, and this has to
 * last from the finger going down until its result. Main thread only.
 */
class RefreshRate(private val activity: Activity, private val moving: () -> Boolean) {
    private var high = false
    private val rest = object : Runnable {
        override fun run() {
            // A fling goes on after the finger has gone.
            if (moving()) Work.main.postDelayed(this, HOLD_MS) else ask(false)
        }
    }

    fun touch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                Work.main.removeCallbacks(rest)
                ask(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> later()
        }
    }

    fun typed() {
        ask(true)
        later()
    }

    fun stop() = Work.main.removeCallbacks(rest)

    private fun later() {
        Work.main.removeCallbacks(rest)
        Work.main.postDelayed(rest, HOLD_MS)
    }

    private fun ask(wanted: Boolean) {
        if (wanted == high) return
        high = wanted
        val window = activity.window
        window.attributes = window.attributes.apply {
            preferredRefreshRate = if (wanted) highest() else 0f
        }
    }

    /** The fastest the screen goes at its present resolution, so that no other one is chosen. */
    private fun highest(): Float {
        // None before the window has a display, and then there is no preference.
        val display = runCatching { activity.display }.getOrNull() ?: return 0f
        val now = display.mode
        return display.supportedModes.filter {
            it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight
        }.maxOfOrNull { it.refreshRate } ?: 0f
    }
}

/**
 * The screen's rate as something was asked for, and the time between the two frames that came
 * next, for the log. Watching draws nothing.
 */
class FrameInterval(activity: Activity) {
    private val hz = runCatching { activity.display?.refreshRate }.getOrNull() ?: 0f
    private var interval = ""
    private var waiting: ((String) -> Unit)? = null

    init {
        val frames = Choreographer.getInstance()
        frames.postFrameCallback { first ->
            frames.postFrameCallback { second ->
                interval = Perf.ms(first, second)
                waiting?.let { it(fields()) }
            }
        }
    }

    private fun fields() = "hz=${Math.round(hz)} interval=$interval"

    /** Calls [action] with the two fields, now or once the second frame has come. */
    fun then(action: (String) -> Unit) {
        if (interval.isEmpty()) waiting = action else action(fields())
    }
}
