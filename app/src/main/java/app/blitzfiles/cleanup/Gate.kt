package app.blitzfiles.cleanup

/** What the user does is given way to for this long. */
private const val QUIET_MILLIS = 700L

/** Holds a scan's threads while the app is not on screen, or is being used. Needs no Android. */
class Gate {
    private var shut = false
    @Volatile
    private var quietAt = 0L

    private fun now() = System.nanoTime() / 1_000_000

    @Synchronized
    fun shut(on: Boolean) {
        shut = on
        if (!on) wake()
    }

    /** The user is doing something. Cheap enough for every touch. */
    fun touched() {
        quietAt = now() + QUIET_MILLIS
    }

    /** Also for a scan that is to stop. */
    @Synchronized
    fun wake() = (this as Object).notifyAll()

    @Synchronized
    fun pass(stopped: () -> Boolean) {
        while (!stopped()) {
            val left = quietAt - now()
            if (shut) (this as Object).wait()
            else if (left > 0) (this as Object).wait(left)
            else return
        }
    }
}
