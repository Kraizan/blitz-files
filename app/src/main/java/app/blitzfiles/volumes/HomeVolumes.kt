package app.blitzfiles.volumes

import android.content.Context
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.outsideTestRoot
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

private const val FILE_NAME = "home-volumes.bin"
private const val MOST = 16

/** A card or drive as home shows it. */
data class HomeVolume(val root: String, val label: String, val free: Long)

/**
 * The cards and drives home last showed, saved beside its numbers, so that one that is still there
 * is in the first frame: volumes are only looked at after it.
 */
object HomeVolumes {
    private var saved: List<HomeVolume>? = null

    private fun file(context: Context) = File(context.noBackupFilesDir, FILE_NAME)

    /** Reads the small file, once. Home's numbers are read with it, ahead of the first frame. */
    @Synchronized
    fun load(context: Context): List<HomeVolume> = saved ?: try {
        DataInputStream(file(context).inputStream().buffered()).use { input ->
            List(input.readInt().coerceIn(0, MOST)) {
                HomeVolume(input.readUTF(), input.readUTF(), input.readLong())
            }
        }.filter { !outsideTestRoot(it.root.toCharArray(), it.root.length) }
    } catch (e: IOException) {
        emptyList()
    }.also { saved = it }

    /** What to show now: what is there, or until that is known what was there last. */
    fun shown(context: Context): List<HomeVolume> {
        val before = load(context)
        if (!Volumes.known) return before
        val now = Volumes.list.map { HomeVolume(it.path, it.label, it.free) }
        if (now != before) {
            synchronized(this) { saved = now }
            val app = context.applicationContext
            Work.home.execute { save(app) }
        }
        return now
    }

    @Synchronized
    private fun save(context: Context) {
        val volumes = saved ?: return
        val file = file(context)
        val temporary = File(file.path + ".tmp")
        try {
            DataOutputStream(temporary.outputStream().buffered()).use { out ->
                out.writeInt(volumes.size)
                for (volume in volumes) {
                    out.writeUTF(volume.root)
                    out.writeUTF(volume.label)
                    out.writeLong(volume.free)
                }
            }
            temporary.renameTo(file)
        } catch (e: IOException) {
            // The next launch shows the older ones.
        }
    }
}
