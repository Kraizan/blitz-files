package app.blitzfiles.view.pdf

/** Previews wait while an open PDF has something being drawn. */
internal object PdfGate {
    private const val LONGEST_WAIT_MS = 2000L
    private val lock = Object()
    private var busy = 0

    fun begin() = synchronized(lock) { busy++ }

    fun end() = synchronized(lock) {
        busy--
        if (busy == 0) lock.notifyAll()
    }

    /** Never for long: a stuck viewer must not stop the lists' pictures for good. */
    fun awaitIdle() = synchronized(lock) {
        if (busy > 0) lock.wait(LONGEST_WAIT_MS)
    }
}
