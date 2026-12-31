package app.blitzfiles.preview

import app.blitzfiles.core.Perf

/**
 * How pictures kept up with the list since the last line was logged: counts and times only.
 * Main thread. Nothing is allocated while rows draw.
 */
object ScrollStats {
    private var shown = 0
    private var missing = 0
    private var memory = 0
    private val made = IntArray(ThumbSource.entries.size)
    private val waits = FloatArray(512)
    private var waited = 0

    /** A row that has a picture to show was drawn for the first time, [thumb] or none yet. */
    fun firstDraw(thumb: Thumbnails.Thumb?) {
        shown++
        if (thumb == null) missing++ else count(thumb)
    }

    /** A row drawn without its picture now has it, [ns] later. */
    fun arrived(thumb: Thumbnails.Thumb, ns: Long) {
        count(thumb)
        if (waited < waits.size) waits[waited++] = ns / 1e6f
    }

    private fun count(thumb: Thumbnails.Thumb) {
        if (thumb.drawn) memory++ else made[thumb.source.ordinal]++
        thumb.drawn = true
    }

    fun log() {
        if (shown == 0) return
        waits.sort(0, waited)
        val median = if (waited == 0) 0f else waits[waited / 2]
        val worst = if (waited == 0) 0f else waits[waited - 1]
        Perf.log("thumbs shown=$shown missing=$missing medianMs=${"%.1f".format(median)}" +
            " worstMs=${"%.1f".format(worst)} memory=$memory ready=${made[0]}" +
            " android=${made[1]} original=${made[2]} embedded=${made[3]}")
        shown = 0
        missing = 0
        memory = 0
        made.fill(0)
        waited = 0
    }
}
