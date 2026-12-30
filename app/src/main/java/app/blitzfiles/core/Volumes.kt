package app.blitzfiles.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import app.blitzfiles.BuildConfig
import app.blitzfiles.NativeVolumes
import app.blitzfiles.R
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class VolumeKind { CARD, USB }

/** An SD card or USB drive that is there now. */
class Volume(
    val path: String,
    /** Android's own name for it. */
    val label: String,
    val kind: VolumeKind,
    val uuid: String,
    val total: Long,
    val free: Long,
    /** Known to take no file of 4 GB or more. */
    val fat32: Boolean,
) {
    val root = path.toByteArray()
}

/** How long a file action waits for the first look at the volumes. */
private const val FIRST_LOOK_S = 5L

/**
 * The cards and drives, followed while the app runs. Nothing is looked at before [start], which
 * waits for the first frame. In a test build there is only the pretend card, in its test folder.
 */
// Only ever the application's context.
@SuppressLint("StaticFieldLeak")
object Volumes {
    @Volatile
    var list: List<Volume> = emptyList()
        private set

    /** Told on the main thread when a volume comes, goes or changes. */
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val thread by lazy { Executors.newSingleThreadExecutor { Thread(it, "blitz-volumes") } }
    private val looked = CountDownLatch(1)

    /** Whether there has been a first look, before which [list] says nothing. */
    val known get() = looked.count == 0L

    @Volatile
    var app: Context? = null
        private set

    /** The test build's pretend card. */
    @Volatile
    private var pretend: String? = null

    fun listen(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun forget(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /** The volume that [path] is on or in, or null for internal storage. */
    fun of(path: ByteArray): Volume? = list.firstOrNull { isWithin(path, it.root) }

    fun of(path: String): Volume? = if (list.isEmpty()) null else of(path.toByteArray())

    /** The volume whose top folder [path] is. */
    fun at(path: ByteArray): Volume? = list.firstOrNull { it.path.toByteArray().contentEquals(path) }

    /** "SD card/Trips": where [folder] is on a volume, or null if it is on none. */
    fun shortFolder(folder: String): String? =
        of(folder)?.let { it.label + folder.substring(minOf(it.path.length, folder.length)) }

    /** Whether [volume] can still be used. Blocking. */
    fun isThere(volume: Volume): Boolean =
        if (BuildConfig.TEST_ROOT.isNotEmpty()) File(volume.path).isDirectory
        else Environment.getExternalStorageState(File(volume.path)).startsWith(Environment.MEDIA_MOUNTED)

    /** A test build started with `--es volume <folder>` gets a pretend card there. */
    fun takePretend(intent: Intent?) {
        if (BuildConfig.TEST_ROOT.isEmpty()) return
        val named = intent?.getStringExtra("volume") ?: return
        val full = if (named.startsWith("/")) named else "${BuildConfig.TEST_ROOT}/$named"
        val inside = full.startsWith("${BuildConfig.TEST_ROOT}/") && !full.endsWith("/") &&
            full.substring(BuildConfig.TEST_ROOT.length + 1).split('/')
                .none { it.isEmpty() || it == "." || it == ".." }
        if (!inside) return
        pretend = full
        refresh()
    }

    /** Starts following volumes. Does nothing the second time. */
    @Synchronized
    fun start(context: Context) {
        if (app != null) return
        val application = context.applicationContext
        app = application
        if (BuildConfig.TEST_ROOT.isEmpty()) {
            val manager = application.getSystemService(StorageManager::class.java)
            manager.registerStorageVolumeCallback(thread, object : StorageManager.StorageVolumeCallback() {
                override fun onStateChanged(volume: StorageVolume) = look()
            })
        }
        refresh()
    }

    /** Looks again, as after an operation has changed the free space. */
    fun refresh() {
        if (app != null) thread.execute(::look)
    }

    /** Waits for the first look, so that no file action goes without the list. Blocking. */
    fun await() {
        if (app != null) looked.await(FIRST_LOOK_S, TimeUnit.SECONDS)
    }

    private fun look() {
        val context = app ?: return
        val found = try {
            if (BuildConfig.TEST_ROOT.isNotEmpty()) pretended(context) else real(context)
        } catch (e: RuntimeException) {
            emptyList()
        }
        val same = found.size == list.size && found.indices.all {
            found[it].path == list[it].path && found[it].label == list[it].label &&
                found[it].free == list[it].free && found[it].total == list[it].total
        }
        if (!same) {
            NativeVolumes.set(packList(found.map { it.root },
                ByteArray(found.size) { if (found[it].fat32) NativeVolumes.FAT32.toByte() else 0 }))
            list = found
        }
        // The first look is told even if it finds nothing: home may still show what was there.
        val first = !known
        looked.countDown()
        if (!same || first) Work.main.post { listeners.forEach { it() } }
    }

    private fun pretended(context: Context): List<Volume> {
        val path = pretend ?: return emptyList()
        val folder = File(path)
        if (!folder.isDirectory && !folder.mkdirs()) return emptyList()
        val space = StatFs(path)
        return listOf(Volume(path, context.getString(R.string.sd_card), VolumeKind.CARD, "pretend",
            space.totalBytes, space.availableBytes, false))
    }

    private fun real(context: Context): List<Volume> {
        val manager = context.getSystemService(StorageManager::class.java)
        val mounts = mounts()
        return manager.storageVolumes.mapNotNull { volume ->
            val state = volume.state
            if (volume.isPrimary || volume.isEmulated || !volume.isRemovable ||
                state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY
            ) return@mapNotNull null
            val folder = volume.directory ?: return@mapNotNull null
            val space = try {
                StatFs(folder.path)
            } catch (e: IllegalArgumentException) {
                return@mapNotNull null
            }
            val label = volume.getDescription(context)
            val mount = mounts[folder.name]
            // The kernel's numbers for the disk: 179 is an SD card's, 8 a USB drive's.
            val kind = when {
                mount?.first?.contains("public:179,") == true -> VolumeKind.CARD
                mount?.first?.contains("public:8,") == true -> VolumeKind.USB
                label.contains("USB", ignoreCase = true) -> VolumeKind.USB
                else -> VolumeKind.CARD
            }
            Volume(folder.path, label, kind, volume.uuid ?: folder.name, space.totalBytes,
                space.availableBytes, mount?.second == "vfat")
        }
    }

    /** By volume id, the device and filesystem under /mnt/media_rw, as far as Android tells. */
    private fun mounts(): Map<String, Pair<String, String>> = try {
        File("/proc/mounts").readLines().mapNotNull { line ->
            val parts = line.split(' ')
            if (parts.size < 3 || !parts[1].startsWith("/mnt/media_rw/")) null
            else parts[1].substringAfterLast('/') to (parts[0] to parts[2])
        }.toMap()
    } catch (e: java.io.IOException) {
        emptyMap()
    }
}
