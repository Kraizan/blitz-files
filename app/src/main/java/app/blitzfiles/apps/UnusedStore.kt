package app.blitzfiles.apps

import android.content.Context
import app.blitzfiles.core.Work
import java.time.ZoneId
import java.util.concurrent.Executors

private const val PREFS = "unused_apps"
private const val MONTHS = "months"
private const val ALLOWED = "allowed"
private const val COUNT = "count"
private const val BYTES = "bytes"

/** What the row on "Free up space" says, as it was last known. */
class Numbers(val allowed: Boolean, val count: Int, val bytes: Long)

/**
 * What has been read about the apps, for the row and the screen, and the little that is kept
 * between runs. Main thread only; reading happens on a thread of its own.
 */
object UnusedStore {
    /** Null while nothing has been read, or without access. */
    var apps: List<InstalledApp>? = null
        private set
    /** Null until it has been looked up. */
    var allowed: Boolean? = null
        private set
    var onRow: (() -> Unit)? = null
    var onScreen: (() -> Unit)? = null

    private var reading = false
    private var readAgain = false
    /** Uninstalled while a read was under way, which may still have them. */
    private val gone = HashSet<String>()
    private val reader by lazy {
        Executors.newSingleThreadExecutor { Thread(it, "blitz-apps") }
    }

    // A file of a few bytes of its own, so that the row can show its numbers in its first frame.
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun period(context: Context) = Period.of(prefs(context).getInt(MONTHS, Period.DEFAULT.months))

    fun setPeriod(context: Context, period: Period) {
        prefs(context).edit().putInt(MONTHS, period.months).apply()
        publish(context)
    }

    fun numbers(context: Context): Numbers? {
        val kept = prefs(context)
        if (!kept.contains(ALLOWED)) return null
        return Numbers(kept.getBoolean(ALLOWED, false), kept.getInt(COUNT, 0),
            kept.getLong(BYTES, 0))
    }

    fun split(context: Context): Split = split(apps.orEmpty(),
        period(context).cutoff(System.currentTimeMillis(), ZoneId.systemDefault()))

    /**
     * Reads everything again. While a read is under way it is left to finish, unless [afresh]
     * says that what it started from has changed: then another follows it.
     */
    fun refresh(context: Context, afresh: Boolean = false) {
        val app = context.applicationContext
        if (reading) {
            readAgain = readAgain || afresh
            return
        }
        reading = true
        gone.clear()
        reader.execute {
            val may = UsageAccess.allowed(app)
            val read = if (may) runCatching { AppReader.read(app) }.getOrNull() else null
            Work.main.post {
                reading = false
                allowed = may
                apps = read?.filter { it.name !in gone } ?: if (may) apps else null
                publish(app)
                if (readAgain) {
                    readAgain = false
                    refresh(app)
                }
            }
        }
    }

    /** Drops what has been uninstalled, and reads [visited]'s size again. */
    fun recheck(context: Context, visited: String?) {
        val app = context.applicationContext
        val names = apps?.map { it.name } ?: return
        reader.execute {
            val left = names.filter { !AppReader.installed(app, it) }
            // Its data may have been cleared on Android's page about it.
            val size = visited?.takeIf { it !in left }?.let { AppReader.sizeOf(app, it) }
            Work.main.post {
                gone.addAll(left)
                apps = apps?.filter { it.name !in left }?.map {
                    if (it.name == visited && size != null && it.bytes != NO_SIZE) {
                        it.copy(bytes = size)
                    } else it
                }
                publish(app)
            }
        }
    }

    fun remove(context: Context, name: String) {
        gone.add(name)
        apps = apps?.filter { it.name != name }
        publish(context)
    }

    private fun publish(context: Context) {
        val may = allowed
        if (may != null && (!may || apps != null)) {
            val split = split(context)
            prefs(context).edit().putBoolean(ALLOWED, may).putInt(COUNT, split.unused.size)
                .putLong(BYTES, split.bytes).apply()
        }
        onRow?.invoke()
        onScreen?.invoke()
    }
}
