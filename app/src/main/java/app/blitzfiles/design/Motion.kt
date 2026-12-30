package app.blitzfiles.design

import android.animation.ValueAnimator
import android.os.Build
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import android.view.animation.PathInterpolator
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Work

/**
 * Every movement: how long, how far, how it slows, and one switch for all of it. Only whole
 * views move, by transforms, over content that is already in place. Main thread only.
 */
object Motion {
    // Milliseconds. The keyboard sets the time of what follows it.
    const val PRESS_OUT = 120
    const val OPEN = 180L
    const val BACK = 160L
    const val MARK = 120L
    const val DOCK = 160L
    const val SEARCH = 200L
    const val SHEET = 220L
    const val SMALL = 120L

    // dp
    const val SHIFT = 16
    const val DOCK_RISE = 12
    const val SHEET_RISE = 96
    const val MESSAGE_RISE = 8

    /** The share of a sheet's height that, dragged down, dismisses it. */
    const val SHEET_DISMISS = 0.3f
    /** How small the clear button starts. */
    const val CLEAR_FROM = 0.6f

    /** Where a frame's time goes, as the log names it. */
    private val PARTS = arrayOf(
        "wait" to FrameMetrics.UNKNOWN_DELAY_DURATION,
        "input" to FrameMetrics.INPUT_HANDLING_DURATION,
        "anim" to FrameMetrics.ANIMATION_DURATION,
        "layout" to FrameMetrics.LAYOUT_MEASURE_DURATION,
        "draw" to FrameMetrics.DRAW_DURATION,
        "sync" to FrameMetrics.SYNC_DURATION,
        "issue" to FrameMetrics.COMMAND_ISSUE_DURATION,
        "swap" to FrameMetrics.SWAP_BUFFERS_DURATION,
    )

    /** Fast start, soft stop, no overshoot. */
    val ease = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** Off in a test build started with --ez noMotion true, to measure without. */
    var switchedOn = true

    /** Also off when the system's animations are. */
    val on get() = switchedOn && ValueAnimator.areAnimatorsEnabled()

    /** Whose frames the transitions are measured by. */
    var window: Window? = null

    /** A finger is down: nothing starts or goes on moving under it. */
    private var held = false
    /** Views that have been moved, and whether sideways. */
    private val moved = HashMap<View, Boolean>()

    /** Puts [view] [distance] pixels aside and lets it settle: sideways, or else downwards. */
    fun enter(view: View, sideways: Boolean, distance: Float, ms: Long) {
        view.animate().cancel()
        if (sideways) view.translationX = 0f else view.translationY = 0f
        if (!on || held) return
        if (sideways) view.translationX = distance else view.translationY = distance
        moved[view] = sideways
        settle(view, sideways, ms)
    }

    /** Lets [view], which has been moved aside, go back to its place. */
    fun settle(view: View, sideways: Boolean, ms: Long) {
        moved[view] = sideways
        val animator = view.animate().setDuration(if (on) ms else 0).setInterpolator(ease)
        if (sideways) animator.translationX(0f) else animator.translationY(0f)
        animator.start()
    }

    /** A finger went down: what is moving stops where it is, and is touched where it is drawn. */
    fun hold() {
        held = true
        for (view in moved.keys) view.animate().cancel()
    }

    /** The finger has lifted: what stopped finishes its way. */
    fun release() {
        held = false
        for ((view, sideways) in moved) {
            if ((if (sideways) view.translationX else view.translationY) != 0f) {
                settle(view, sideways, SMALL)
            }
        }
    }

    val isHeld get() = held

    /** [view] is on its way out, and a new touch is not to stop it. */
    fun forget(view: View) {
        moved.remove(view)
    }

    /** Forgets the views of an activity that is going. */
    fun reset() {
        moved.clear()
        held = false
        window = null
    }

    /**
     * Logs the frames of the [ms] from now as one transition: how many, how many missed their
     * deadline, and the longest. Measured with motion off too, to compare.
     */
    fun track(kind: String, ms: Long) {
        val stop = measure(kind)
        Work.main.postDelayed(stop, ms)
    }

    /** As [track], for a transition that ends when it ends: call what this returns. */
    fun measure(kind: String): () -> Unit {
        val target = window ?: return {}
        var frames = 0
        var late = 0
        var longest = 0L
        // Only Android 11 needs the display asked, which the first frame is better without.
        @Suppress("DEPRECATION")
        val period = if (Build.VERSION.SDK_INT >= 31) 0L
            else (1e9 / target.windowManager.defaultDisplay.refreshRate).toLong()
        val parts = LongArray(PARTS.size)
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = if (Build.VERSION.SDK_INT >= 31) {
                metrics.getMetric(FrameMetrics.DEADLINE)
            } else period
            frames++
            if (total > deadline) late++
            if (total > longest) {
                longest = total
                PARTS.forEachIndexed { i, part -> parts[i] = metrics.getMetric(part.second) }
            }
        }
        target.addOnFrameMetricsAvailableListener(listener, Work.main)
        // A little longer, for the last frame's figures to arrive.
        return { Work.main.postDelayed({
            // Gone already if the activity is.
            runCatching { target.removeOnFrameMetricsAvailableListener(listener) }
            Perf.log("transition kind=$kind frames=$frames late=$late" +
                " longest=${Perf.ms(0, longest)} motion=${if (on) "on" else "off"}" +
                PARTS.indices.joinToString("") { " ${PARTS[it].first}=${Perf.ms(0, parts[it])}" })
        }, 100) }
    }
}
