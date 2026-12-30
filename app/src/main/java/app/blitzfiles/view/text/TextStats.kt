package app.blitzfiles.view.text

import android.os.Debug
import app.blitzfiles.core.Perf

private const val LATE = 1.5f
private const val KB = 1024L

/** The viewer's BlitzPerf lines: times and counts only. Main thread; nothing is allocated per frame. */
class TextStats {
    private var openedAt = 0L
    private var firstText = false
    private var lastFrame = 0L
    private var frames = 0
    private var late = 0

    fun opened() {
        openedAt = Perf.now()
        firstText = false
    }

    /** True once, for the frame that first has text. */
    fun takeFirstText(): Boolean = (!firstText && openedAt != 0L).also { if (it) firstText = true }

    fun logFirstText(committedAt: Long) = Perf.log("textFirst ms=${Perf.ms(openedAt, committedAt)}")

    fun logIndex(rows: Long, length: Long) {
        val runtime = Runtime.getRuntime()
        Perf.log("textIndex ms=${Perf.ms(openedAt)} rows=$rows bytes=$length" +
            " javaKb=${(runtime.totalMemory() - runtime.freeMemory()) / KB}" +
            " nativeKb=${Debug.getNativeHeapAllocatedSize() / KB}")
    }

    /** A frame of a fling, at [time] ms, on a screen whose frames are [interval] ms apart. */
    fun frame(time: Long, interval: Float) {
        if (lastFrame != 0L) {
            frames++
            if (time - lastFrame > interval * LATE) late++
        }
        lastFrame = time
    }

    fun flingEnded() {
        if (frames > 0) Perf.log("textScroll frames=$frames late=$late")
        lastFrame = 0
        frames = 0
        late = 0
    }
}
