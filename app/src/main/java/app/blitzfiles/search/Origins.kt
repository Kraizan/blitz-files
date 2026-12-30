package app.blitzfiles.search

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.Downloads
import app.blitzfiles.core.Perf
import app.blitzfiles.core.outsideTestRoot
import app.blitzfiles.core.packList
import java.io.File
import java.util.concurrent.Executors

private const val REFRESH_AFTER_MS = 30_000L
private const val CACHE_NAME = "origins.bin"
/** A path longer than this can't be written to the cache, and no real one is. */
private const val LONGEST_PATH = 4096

/**
 * Where downloads came from, read from MediaStore off the main thread and kept in the app's
 * cache. Never logged. Anything that can't be read is simply not there.
 */
object Origins {
    private val thread = Executors.newSingleThreadExecutor {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            it.run()
        }, "blitz-origins")
    }

    /** By full path. */
    @Volatile
    private var known = emptyMap<String, Origin>()
    /** Touched on [thread] only. */
    private var readAt = 0L

    /** Whether any file's origin is known, so that a search can ask about them. */
    val any get() = known.isNotEmpty()

    /** Reads again, unless that was done a moment ago. The first call starts from the cache. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        thread.execute {
            val now = SystemClock.elapsedRealtime()
            if (readAt != 0L && now - readAt < REFRESH_AFTER_MS) return@execute
            val cache = File(app.cacheDir, CACHE_NAME)
            if (readAt == 0L) {
                val kept = runCatching { cache.inputStream().buffered().use(Origin::read) }
                kept.getOrNull()?.let { publish(it.filterKeys(::allowed)) }
            }
            readAt = now
            val start = Perf.now()
            val found = query(app) ?: return@execute
            publish(found)
            Perf.log("origins ms=${Perf.ms(start)} count=${found.size}")
            runCatching {
                val temp = File(app.cacheDir, "$CACHE_NAME.tmp")
                temp.outputStream().buffered().use { Origin.write(found, it) }
                temp.renameTo(cache)
            }
        }
    }

    /** What accounts for the file at [path] matching [query] when its name doesn't, or null. */
    fun from(path: String, name: String, query: String): String? {
        val origin = known[path] ?: return null
        val line = NativeSearch.explains(name.toByteArray(),
            origin.parts.joinToString("\n").toByteArray(), query.toByteArray())
        return origin.parts.getOrNull(line)
    }

    private fun allowed(path: String) =
        path.length <= LONGEST_PATH && !outsideTestRoot(path.toCharArray(), path.length)

    private fun publish(origins: Map<String, Origin>) {
        known = origins
        val entries = origins.entries.toList()
        val types = ByteArray(entries.size)
        NativeSearch.setExtras(
            packList(entries.map { it.key.toByteArray() }, types),
            packList(entries.map { it.value.parts.joinToString("\n").toByteArray() }, types))
    }

    /**
     * The downloads that say where they are from. With All files access the addresses of every
     * app's downloads can be read; the saving app's name only of apps that are visible to us,
     * which the manifest asks for those with a launcher icon.
     */
    private fun query(context: Context): Map<String, Origin>? = try {
        val packages = context.packageManager
        val labels = HashMap<String, String?>()
        context.contentResolver.query(
            Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(Downloads.DATA, Downloads.DOWNLOAD_URI, Downloads.REFERER_URI,
                Downloads.OWNER_PACKAGE_NAME),
            // Nothing may be asked of the owner here: that would leave out all other apps' files.
            null, null, null,
        )?.use { cursor ->
            val found = HashMap<String, Origin>()
            while (cursor.moveToNext()) {
                val path = cursor.getString(0) ?: continue
                if (!allowed(path)) continue
                val saver = cursor.getString(3)?.takeIf { it != context.packageName }
                val app = saver?.let { labels.getOrPut(it) { label(packages, it) } }
                Origin.of(cursor.getString(2), cursor.getString(1), app)?.let { found[path] = it }
            }
            found
        }
    } catch (e: Exception) {
        null
    }

    /** The app's name, or null for one the user never opens, such as a part of the system. */
    private fun label(packages: PackageManager, name: String): String? = try {
        packages.getLaunchIntentForPackage(name)?.let {
            packages.getApplicationLabel(packages.getApplicationInfo(name, 0)).toString()
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }
}
