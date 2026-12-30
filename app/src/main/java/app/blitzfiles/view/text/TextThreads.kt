package app.blitzfiles.view.text

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** The text viewer's threads, apart from the lists' so that neither waits for the other. */
object TextThreads {
    /** Opens files and lays out the rows that are about to be seen. */
    val read: ExecutorService by lazy { single("blitz-text-read", Process.THREAD_PRIORITY_DISPLAY) }
    /** Counts lines. */
    val index: ExecutorService by lazy { single("blitz-text-index", Process.THREAD_PRIORITY_BACKGROUND) }

    private fun single(name: String, priority: Int): ExecutorService = Executors.newSingleThreadExecutor {
        Thread({
            Process.setThreadPriority(priority)
            it.run()
        }, name)
    }
}
