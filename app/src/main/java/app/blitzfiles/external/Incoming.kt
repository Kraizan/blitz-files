package app.blitzfiles.external

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import app.blitzfiles.core.extensionOf
import app.blitzfiles.core.openForReading
import java.io.File
import java.io.InputStream

private const val FOLDER = "incoming"

/** Where copies of what other apps show are kept. */
fun incomingDir(context: Context) = File(context.cacheDir, FOLDER)

fun isIncomingCopy(context: Context, path: ByteArray) =
    String(path, Charsets.UTF_8).startsWith(incomingDir(context).path + "/")

/** What is known of a file another app handed over, before it is read. */
class Named(val name: String, val size: Long)

/** An open file of another app's. */
class Opened(
    val stream: InputStream,
    /** Its length, or -1 if it has none to say. */
    val length: Long,
    /** Where it is on shared storage, if that is a whole file Blitz can read by itself. */
    val path: String?,
)

/** Reading what other apps hand over. Everything here blocks, and none of it is trusted. */
object Incoming {
    /** A safe name and the size of [uri], or -1 where the other app doesn't say. */
    fun describe(context: Context, uri: Uri, type: String?, fallback: String): Named {
        var name: String? = null
        var size = -1L
        var mime = type
        try {
            if (uri.scheme == "content") {
                context.contentResolver.query(uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
                )?.use {
                    if (it.moveToFirst()) {
                        val names = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizes = it.getColumnIndex(OpenableColumns.SIZE)
                        if (names >= 0 && !it.isNull(names)) name = it.getString(names)
                        if (sizes >= 0 && !it.isNull(sizes)) size = it.getLong(sizes)
                    }
                }
                if (mime == null || '*' in mime!!) mime = context.contentResolver.getType(uri)
            } else {
                size = File(uri.path.orEmpty()).length()
            }
        } catch (e: Exception) {
            // Another app's provider: whatever it throws, the file may still open.
        }
        val map = MimeTypeMap.getSingleton()
        val extension = mime?.let(map::getExtensionFromMimeType)
        val raw = name ?: uri.lastPathSegment
        return Named(cleanName(raw, extension, fallback), maxOf(-1L, size))
    }

    /** The type of a file called [name], or null. */
    fun typeOf(name: String): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extensionOf(name))

    /** Opens [uri] to read. Never one of the app's own files, however it is named. */
    fun open(context: Context, uri: Uri, cancel: CancellationSignal): Opened {
        try {
            val app = context.packageName
            if (uri.scheme == "file") {
                val file = openForReading(uri.path.orEmpty().toByteArray())
                    ?: throw CopyFailed(Failure.CANNOT_READ)
                val real = realPath(file)
                if (real == null || !isShared(real, app) || !isRegular(file)) {
                    file.close()
                    throw CopyFailed(Failure.NOT_ALLOWED)
                }
                return Opened(ParcelFileDescriptor.AutoCloseInputStream(file), file.statSize, real)
            }
            if (uri.scheme != "content") throw CopyFailed(Failure.NOT_ALLOWED)
            val asset = context.contentResolver.openAssetFileDescriptor(uri, "r", cancel)
                ?: throw CopyFailed(Failure.CANNOT_READ)
            val file = asset.parcelFileDescriptor
            val real = realPath(file)
            if (real != null && isOwnFile(real, app)) {
                asset.close()
                throw CopyFailed(Failure.NOT_ALLOWED)
            }
            val whole = asset.startOffset == 0L &&
                (asset.declaredLength < 0 || asset.declaredLength == file.statSize)
            val path = real?.takeIf {
                whole && isShared(it, app) && isRegular(file) && isSameFile(file, it)
            }
            val length = if (asset.declaredLength >= 0) asset.declaredLength else file.statSize
            return Opened(asset.createInputStream(), length, path)
        } catch (e: CopyFailed) {
            throw e
        } catch (e: Exception) {
            // Revoked, gone, or a provider that fails in its own way.
            throw CopyFailed(if (cancel.isCanceled) Failure.CANCELLED else Failure.CANNOT_READ)
        }
    }

    private fun realPath(file: ParcelFileDescriptor): String? = try {
        Os.readlink("/proc/self/fd/${file.fd}").takeIf { it.startsWith("/") }
    } catch (e: Exception) {
        null
    }

    private fun isRegular(file: ParcelFileDescriptor) = try {
        OsConstants.S_ISREG(Os.fstat(file.fileDescriptor).st_mode)
    } catch (e: Exception) {
        false
    }

    private fun isSameFile(file: ParcelFileDescriptor, path: String) = try {
        val open = Os.fstat(file.fileDescriptor)
        val named = Os.stat(path)
        // FUSE and the disk under it number devices differently; size and time also match.
        File(path).canRead() && open.st_size == named.st_size && open.st_mtime == named.st_mtime
    } catch (e: Exception) {
        false
    }
}
