package app.blitzfiles.external

import app.blitzfiles.core.Work
import java.io.File

/** The file another app was last allowed to write, so that coming back shows it as it is now. */
object Edited {
    private class Before(val path: ByteArray, val size: Long, val time: Long)

    /** Set and read on [Work.stat]. */
    private var before: Before? = null

    @Volatile
    private var waiting = false

    private fun look(path: ByteArray): Before {
        val file = File(String(path, Charsets.UTF_8))
        return Before(path, file.length(), file.lastModified())
    }

    /** [path] is being handed over to be changed. */
    fun handedOver(path: ByteArray) {
        waiting = true
        Work.stat.execute { before = look(path) }
    }

    /** Blitz is back: calls [changed] on the main thread if that file is not what it was. */
    fun returned(changed: (ByteArray) -> Unit) {
        if (!waiting) return
        Work.stat.execute {
            val old = before ?: return@execute
            val now = look(old.path)
            if (now.size == old.size && now.time == old.time) return@execute
            before = now
            Work.main.post { changed(old.path) }
        }
    }
}
