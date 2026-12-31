package app.blitzfiles.cleanup

import android.content.Context
import app.blitzfiles.core.Work
import java.io.File

/**
 * The files Blitz has opened, for "Old files": Android doesn't say when a file was last read,
 * storage being mounted noatime.
 */
object Opened {
    fun file(context: Context) = File(context.noBackupFilesDir, "cleanup/opened")

    /** Notes that [path] was opened. Costs the caller no more than handing it over. */
    fun note(context: Context, path: ByteArray) {
        val file = file(context)
        Work.count.execute { OpenedLog(file).note(path, System.currentTimeMillis() / 1000) }
    }
}
