package app.blitzfiles.external

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The most that is copied into the cache only to look at it. */
const val LOOK_MOST = 2L shl 30
/** What storage keeps free, whatever is being copied. */
const val SPARE = 64L shl 20
private const val CHUNK = 256 * 1024

enum class Failure { CANCELLED, TOO_BIG, NO_SPACE, CANNOT_READ, CANNOT_WRITE, NOT_ALLOWED }

class CopyFailed(val failure: Failure) : IOException(failure.name)

/** How much may be written where [free] bytes are, keeping [SPARE] of them and at most [most]. */
fun limitFor(free: Long, most: Long = Long.MAX_VALUE): Long = minOf(most, maxOf(0L, free - SPARE))

/**
 * Copies until the end, a cancel, or more than [limit] bytes, so that a stream without an end
 * stops too. Returns the bytes written. [over] is what going past the limit means.
 */
fun copyLimited(
    from: InputStream, to: OutputStream, limit: Long, over: Failure,
    cancelled: () -> Boolean, copied: (Long) -> Unit,
): Long {
    val buffer = ByteArray(CHUNK)
    var total = 0L
    while (true) {
        if (cancelled()) throw CopyFailed(Failure.CANCELLED)
        val read = try {
            from.read(buffer)
        } catch (e: IOException) {
            throw CopyFailed(Failure.CANNOT_READ)
        } catch (e: RuntimeException) {
            throw CopyFailed(Failure.CANNOT_READ)
        }
        if (read < 0) return total
        if (read > limit - total) throw CopyFailed(over)
        to.write(buffer, 0, read)
        total += read
        copied(total)
    }
}

/**
 * Whether the file at [path], with every link resolved, is one of this app's own: its private
 * folders, or its folders under Android/.
 */
fun isOwnFile(path: String, app: String): Boolean =
    (path.startsWith("/data/") || "/Android/" in path) && path.split('/').any { it == app }

/** Whether [path], with every link resolved, is on shared storage and not the app's own. */
fun isShared(path: String, app: String): Boolean =
    path.startsWith("/storage/") && !isOwnFile(path, app) && !path.endsWith(" (deleted)")
