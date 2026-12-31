package app.blitzfiles.archive

import android.content.Context
import app.blitzfiles.core.ARRANGE_FOLDERS_FIRST
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Order
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.packList
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

// What can go wrong beyond the errno values: the engine's E_ constants; a test holds them equal.
const val E_DAMAGED = 1001
const val E_PASSWORD = 1002
const val E_WRONG_PASSWORD = 1003
const val E_UNSUPPORTED = 1004
const val E_TOO_MANY = 1005
const val E_UNSAFE = 1006
const val E_VOLUME = 1007
const val E_MEMORY = 1008

private const val ENOENT = 2
private const val EIO = 5
private const val ENOTDIR = 20
private const val EISDIR = 21
private const val SLASH = '/'.code.toByte()
private const val DOT = '.'.code.toByte()
/** Where the copies of files opened from archives are kept, under the app's cache. */
private const val COPIES = "zip"

/** The words for a code of the ones above, or null for any other. */
fun archiveError(code: Int): Int? = when (code) {
    E_DAMAGED -> R.string.zip_damaged
    E_PASSWORD -> R.string.zip_needs_password
    E_WRONG_PASSWORD -> R.string.zip_wrong_password
    E_UNSUPPORTED -> R.string.zip_unsupported
    E_TOO_MANY -> R.string.zip_too_many
    E_UNSAFE -> R.string.zip_unsafe
    E_VOLUME -> R.string.zip_part_missing
    E_MEMORY -> R.string.zip_memory
    else -> null
}

private val ENDINGS = arrayOf(".zip", ".rar", ".7z")

/** A file that opens as a folder, going by its name. */
fun isArchiveName(path: ByteArray): Boolean = ENDINGS.any { end ->
    path.size > end.length &&
        end.indices.all { path[path.size - end.length + it].toInt().toChar().lowercaseChar() == end[it] }
}

/** For "name.part3.rar", the path of "name.part1.rar" in as many digits; otherwise null. */
fun firstPart(path: ByteArray): ByteArray? {
    val text = String(path, Charsets.ISO_8859_1)
    val part = Regex("""\.part(\d+)\.rar$""", RegexOption.IGNORE_CASE).find(text)?.groups?.get(1)
        ?: return null
    if (part.value.trimStart('0') == "1") return null
    return text.replaceRange(part.range, "1".padStart(part.value.length, '0'))
        .toByteArray(Charsets.ISO_8859_1)
}

/**
 * The passwords of archives whose list is itself encrypted, so that their folders can be walked.
 * Held in memory only, for as long as the app's process lives.
 */
object Unlocked {
    private val passwords = ConcurrentHashMap<String, ByteArray>()

    private fun key(zip: ByteArray) = String(zip, Charsets.ISO_8859_1)

    operator fun get(zip: ByteArray): ByteArray? = passwords[key(zip)]

    operator fun set(zip: ByteArray, password: ByteArray) {
        passwords[key(zip)] = password
    }

    fun forget(zip: ByteArray) {
        passwords.remove(key(zip))
    }
}

/** One entry of a folder in an archive. */
class Child(val name: ByteArray, val folder: Boolean, val locked: Boolean, val size: Long, val mtime: Long)

/**
 * The folder [inner] ("" for the top) of the archive at [zip], or what went wrong; [missing] is
 * the name of the part that a split archive lacks.
 */
class Contents(val error: Int, val children: List<Child>, val missing: String = "")

fun readArchive(zip: ByteArray, inner: ByteArray): Contents {
    val data = NativeArchive.list(zip, inner, Unlocked[zip] ?: ByteArray(0))
        ?: return Contents(EIO, emptyList())
    val from = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    val status = from.int
    if (status < 0) {
        return Contents(-status, emptyList(), String(data, 4, data.size - 4, Charsets.UTF_8))
    }
    fun bytes() = ByteArray(from.int).also { from.get(it) }
    return Contents(0, List(from.int) {
        val name = bytes()
        val folder = from.get().toInt() != 0
        val locked = from.get().toInt() != 0
        Child(name, folder, locked, from.long, from.long)
    })
}

/** Set on a [Listing] that shows a folder of an archive. Its names are in name order. */
class Archived(
    val zip: ByteArray,
    /** The folder shown, inside the archive; empty for its top. */
    val inner: ByteArray,
    private val names: PackedList,
    /** (size, mtime) pairs in the order of [names]. */
    private val stats: LongArray,
    private val locked: BooleanArray,
) {
    /** The listing in [order]. Sorting uses what the archive says: storage has none of this. */
    fun listing(dir: ByteArray, order: Order): Listing {
        var sorted = names
        var values = stats
        if (!order.isName) {
            values = stats.copyOf()
            sorted = PackedList(NativeCore.sortListing(names.bytes, order.by, order.descending,
                if (order.foldersFirst) ARRANGE_FOLDERS_FIRST else 0, values))
        }
        return Listing(dir, sorted, raw = names).also {
            it.archive = this
            it.order = order
            it.setStats(0, values, sorted.count)
        }
    }

    /** The path inside the archive of the entry [name] of the folder shown. */
    fun path(name: ByteArray): ByteArray = if (inner.isEmpty()) name else inner + SLASH + name

    fun isLocked(name: ByteArray): Boolean =
        (0 until names.count).any { locked[it] && names.entry(it).contentEquals(name) }

    fun anyLocked() = locked.any { it }
}

/** The last archive whose list could not be read, and why, for whoever says so. */
class ListFailure(val zip: ByteArray, val missing: String)

@Volatile
var listFailure: ListFailure? = null
    private set

/**
 * The listing of [dir] if it is an archive or lies inside one, or null if it is an ordinary
 * folder. A path with no archive's ending in it costs nothing. Blocking.
 */
fun archiveListing(root: ByteArray, dir: ByteArray, showHidden: Boolean, order: () -> Order): Listing? {
    for (end in root.size + 1..dir.size) {
        if (end < dir.size && dir[end] != SLASH) continue
        val zip = dir.copyOf(end)
        if (!isArchiveName(zip)) continue
        val inner = if (end < dir.size) dir.copyOfRange(end + 1, dir.size) else ByteArray(0)
        val found = readArchive(zip, inner)
        // A folder that only has the name of one.
        if (found.error == EISDIR || found.error == ENOENT || found.error == ENOTDIR) continue
        if (found.error != 0) {
            listFailure = ListFailure(zip, found.missing)
            val failed = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(-found.error)
            return Listing(dir, PackedList(failed.array()))
        }
        val shown = found.children.filter { showHidden || it.name.firstOrNull() != DOT }
        val types = ByteArray(shown.size) { if (shown[it].folder) PackedList.DIRECTORY.toByte() else 0 }
        val stats = LongArray(shown.size * 2)
        // An entry without a time takes the archive's own.
        val own = File(String(zip, Charsets.UTF_8)).lastModified() / 1000
        shown.forEachIndexed { i, child ->
            stats[i * 2] = child.size
            stats[i * 2 + 1] = if (child.mtime > 0) child.mtime else own
        }
        val names = PackedList(packList(shown.map { it.name }, types))
        val locked = BooleanArray(shown.size) { shown[it].locked }
        return Archived(zip, inner, names, stats, locked).listing(dir, order())
    }
    return null
}

/** The file inside an archive that a copy in the cache was made of. */
class CopyOrigin(val zip: ByteArray, val inner: ByteArray, val locked: Boolean) {
    /** Its path as the app shows it: the archive's, then the one inside. */
    val place get() = zip + SLASH + inner
}

/** By the copy's path. Main thread only; the viewer does not outlive the process. */
private val origins = HashMap<String, CopyOrigin>()

fun rememberCopy(copy: File, origin: CopyOrigin) {
    origins[copy.path] = origin
}

fun copyOrigin(path: ByteArray): CopyOrigin? = origins[String(path, Charsets.UTF_8)]

fun copiesDir(context: Context) = File(context.cacheDir, COPIES)

/** Whether [path] is a copy made to look at a file of an archive. */
fun isArchiveCopy(context: Context, path: ByteArray) =
    String(path, Charsets.UTF_8).startsWith(copiesDir(context).path + "/")
