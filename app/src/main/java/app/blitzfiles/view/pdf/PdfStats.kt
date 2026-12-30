package app.blitzfiles.view.pdf

import android.view.Choreographer
import app.blitzfiles.core.Perf

private const val SAMPLES = 128
/** A frame this many refresh periods after the last one came late. */
private const val LATE = 1.5f

/** BlitzPerf lines for one open document. Never paths. Main thread. */
internal class PdfStats : Choreographer.FrameCallback {
    private var openedAt = 0L
    private var sharp = false
    private val renders = FloatArray(SAMPLES)
    private var rendered = 0
    private var frames = 0
    private var late = 0
    private var notReady = 0
    private var peak = 0L
    private var lastFrame = 0L
    private var periodNs = 0L
    private var moving = false

    fun opened() {
        openedAt = Perf.now()
        sharp = false
        rendered = 0
        peak = 0
    }

    fun firstSharp() {
        if (sharp) return
        sharp = true
        Perf.log("pdfOpenToSharp ms=${Perf.ms(openedAt)}")
    }

    fun rendered(since: Long, bytes: Long) {
        renders[rendered++ % SAMPLES] = (Perf.now() - since) / 1e6f
        peak = maxOf(peak, bytes)
    }

    /** A frame drawn in motion with a page on screen that had no picture yet. */
    fun pageNotReady() {
        if (moving) notReady++
    }

    fun moving(refreshRate: Float) {
        if (moving) return
        moving = true
        periodNs = (1e9f / refreshRate).toLong()
        frames = 0
        late = 0
        notReady = 0
        lastFrame = 0
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        if (!moving) return
        if (lastFrame != 0L) {
            frames++
            if (now - lastFrame > periodNs * LATE) late++
        }
        lastFrame = now
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun still() {
        if (!moving) return
        stop()
        Perf.log("pdfScroll frames=$frames late=$late notReady=$notReady")
    }

    private fun stop() {
        moving = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    fun closed() {
        stop()
        val count = minOf(rendered, SAMPLES)
        if (count == 0) return
        val median = renders.copyOf(count).also { it.sort() }[count / 2]
        Perf.log("pdfRender medianMs=$median count=$rendered")
        Perf.log("pdfMemory peakKb=${peak / 1024}")
    }
}
