package app.blitzfiles.browse

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.FileObserver
import android.os.SystemClock
import android.provider.MediaStore
import app.blitzfiles.core.Work
import app.blitzfiles.core.textOf
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A burst of changes, such as a download's writes, is looked at this long after its first. */
private const val GATHER_MS = 1500L
/** The longest that a stream of MediaStore changes is gathered for. */
private const val LONGEST_GATHER_MS = 12_000L
/**
 * More events than this in one gathering and no names are trusted: the system drops events when
 * too many wait, without saying so to a [FileObserver].
 */
private const val MOST_EVENTS = 500

/**
 * How long to gather what follows, when a change comes [sinceTold] after the last was told of,
 * having been gathered for [last]: a single change is told promptly, and a stream of them less
 * and less often.
 */
fun gatherFor(last: Long, sinceTold: Long?) =
    if (sinceTold == null || sinceTold > GATHER_MS) GATHER_MS
    else minOf(last * 2, LONGEST_GATHER_MS)

/** The names that events were about since the last were taken. From any thread. */
class Touched {
    private var names = HashSet<String>()
    private var events = 0
    private var all = false

    /** [name] is null where the event doesn't say. */
    @Synchronized
    fun add(name: String?) {
        // A name that wasn't UTF-8 comes through changed, and would match no entry.
        if (name == null || '\uFFFD' in name || ++events > MOST_EVENTS) all = true
        else names.add(name)
    }

    /** Them, or null if any entry may have changed. */
    @Synchronized
    fun take(): Set<String>? {
        val taken = names.takeUnless { all }
        names = HashSet()
        events = 0
        all = false
        return taken
    }
}

private const val EVENTS = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or
    FileObserver.MOVED_TO or FileObserver.MODIFY or FileObserver.CLOSE_WRITE or
    FileObserver.DELETE_SELF or FileObserver.MOVE_SELF

/** What there is to watch for the list on screen. */
sealed interface Watched {
    object Off : Watched
    /** One folder's own entries, and nothing below them. */
    class Folder(val dir: ByteArray) : Watched
    /** MediaStore's files, which categories and home are made from. */
    object Media : Watched
}

/**
 * Tells [changed] on the main thread when what is on screen may have changed, while the screen
 * is visible: with the names that changed in a watched folder, or null if it can't say which.
 * Changes are gathered, so that it is told at most once every [GATHER_MS].
 */
class FolderWatch(context: Context, private val changed: (Set<String>?) -> Unit) {
    private val resolver = context.applicationContext.contentResolver
    private var wanted: Watched = Watched.Off
    private var visible = true

    private val waiting = AtomicBoolean()
    private val touched = Touched()
    private var gathered = GATHER_MS
    private var toldAt: Long? = null
    private val tell = Runnable {
        waiting.set(false)
        toldAt = SystemClock.elapsedRealtime()
        val names = touched.take()
        if (visible) changed(if (wanted === Watched.Media) null else names)
    }

    /** Only the watching thread uses these: a folder's path takes a moment to look up. */
    private var files: FileObserver? = null
    private var media: ContentObserver? = null

    fun show(next: Watched) {
        val before = wanted
        if (before === next ||
            before is Watched.Folder && next is Watched.Folder && before.dir.contentEquals(next.dir)
        ) return
        wanted = next
        touched.take()
        toldAt = null
        if (visible) watch(next)
    }

    /** Nothing is watched while the screen can't be seen. */
    fun visible(on: Boolean) {
        if (visible == on) return
        visible = on
        watch(if (on) wanted else Watched.Off)
        if (!on) Work.main.removeCallbacks(tell)
        waiting.set(false)
    }

    /** A folder's changes are few lines of work each; MediaStore's are whole queries. */
    private fun noticed(media: Boolean) {
        if (!waiting.compareAndSet(false, true)) return
        gathered = if (!media) GATHER_MS
            else gatherFor(gathered, toldAt?.let { SystemClock.elapsedRealtime() - it })
        Work.main.postDelayed(tell, gathered)
    }

    private fun watch(next: Watched) = Work.check.execute {
        files?.stopWatching()
        files = null
        media?.let(resolver::unregisterContentObserver)
        media = null
        when (next) {
            Watched.Off -> {}
            is Watched.Folder -> {
                // A name that isn't valid UTF-8 can't be watched.
                val path = textOf(next.dir) ?: return@execute
                files = object : FileObserver(File(path), EVENTS) {
                    override fun onEvent(event: Int, name: String?) {
                        touched.add(name)
                        noticed(media = false)
                    }
                }.also { it.startWatching() }
            }
            Watched.Media -> media = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean, uri: Uri?) = noticed(media = true)
            }.also {
                resolver.registerContentObserver(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, it)
            }
        }
    }
}
