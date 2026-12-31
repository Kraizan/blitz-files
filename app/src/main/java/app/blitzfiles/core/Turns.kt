package app.blitzfiles.core

/**
 * The heavy work behind the screen, what goes first, first. Those of rank 0 are what the user
 * asked for and watches: they never wait.
 */
enum class Priority(val rank: Int) {
    COPY(0), FOLDER_SIZES(0), REFRESH(1), PHOTOS(2), READING(3), GROUPING(4),
}

/** The one way to call off work that takes turns. From any thread. */
class Cancel : () -> Boolean {
    @Volatile
    var cancelled = false
        private set

    fun cancel() {
        cancelled = true
        Turns.wake()
    }

    override fun invoke() = cancelled
}

/**
 * Background work takes turns. Each does its work a unit at a time, such as one photo or one PDF,
 * on a thread of its own, and a unit waits while anything of a higher priority is under way or
 * waiting. A unit must not start another: it could wait for itself.
 */
object Turns {
    private val lock = Object()
    private val wanted = IntArray(Priority.entries.maxOf { it.rank } + 1)

    /**
     * Runs [work] when its turn comes, or at once if [hurry]. Null if [cancel] was called while
     * it waited, and then it isn't run.
     */
    fun <T> take(
        priority: Priority, cancel: Cancel? = null, hurry: () -> Boolean = { false }, work: () -> T,
    ): T? {
        synchronized(lock) {
            wanted[priority.rank]++
            // Those lower must see it.
            lock.notifyAll()
        }
        try {
            synchronized(lock) {
                while (cancel?.cancelled != true && !hurry() &&
                    (0 until priority.rank).any { wanted[it] > 0 }) {
                    lock.wait()
                }
            }
            return if (cancel?.cancelled == true) null else work()
        } finally {
            synchronized(lock) {
                wanted[priority.rank]--
                lock.notifyAll()
            }
        }
    }

    /** Something a wait depends on has changed. */
    fun wake() = synchronized(lock) { lock.notifyAll() }
}
