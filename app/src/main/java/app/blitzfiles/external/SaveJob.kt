package app.blitzfiles.external

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.CancellationSignal
import android.os.StatFs
import android.system.ErrnoException
import android.system.OsConstants
import app.blitzfiles.BuildConfig
import app.blitzfiles.core.Work
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** How names of files still being written begin. */
private const val TEMP = ".blitz-saving-"
private const val TELL_MS = 100L

/** One file to keep: another app's [uri], or a [copy] already in the cache. */
class SaveItem(val uri: Uri?, val name: String, val size: Long, val copy: File? = null)

/**
 * Writes files into a folder, one after the other, each under a temporary name until it is whole.
 * Nothing is ever replaced: a taken name gets a number. It outlives the activity.
 */
class SaveJob private constructor(
    private val app: Context, val items: List<SaveItem>, val dest: File,
) {
    /** Bytes written, and in all, or -1 if some size isn't known. */
    @Volatile var done = 0L
        private set
    val total = if (items.any { it.size < 0 }) -1L else items.sumOf { it.size }
    @Volatile var index = 0
        private set

    /** What has been saved, in order. Complete once [ended]. */
    val saved = ArrayList<File>()
    var failure: Failure? = null
        private set
    var ended = false
        private set
    /** Main thread: progress, and the end. */
    var onChange: (() -> Unit)? = null

    private val cancelling = CancellationSignal()
    @Volatile private var temp: File? = null
    @Volatile private var source: InputStream? = null

    /** Main thread. What is whole stays; what was being written goes. */
    fun cancel() {
        if (ended) return
        cancelling.cancel()
        // A read that never returns must not keep the file, or the user, waiting.
        temp?.delete()
        val open = source
        Thread({ try { open?.close() } catch (e: IOException) {} }, "blitz-save-close").start()
        finish(Failure.CANCELLED)
    }

    private fun finish(failed: Failure?) {
        if (ended) return
        ended = true
        failure = failed
        if (running === this) running = null
        SaveService.end()
        onChange?.invoke()
    }

    private fun run() {
        var failed: Failure? = null
        try {
            check()
            var written = 0L
            for ((i, item) in items.withIndex()) {
                index = i
                val file = write(item, written)
                written += file.length()
                Work.main.post { saved.add(file) }
                MediaScannerConnection.scanFile(app, arrayOf(file.path), null, null)
            }
        } catch (e: CopyFailed) {
            failed = e.failure
        } catch (e: IOException) {
            failed = failureOf(e)
        } catch (e: RuntimeException) {
            failed = Failure.CANNOT_WRITE
        }
        Work.main.post { finish(failed) }
    }

    private fun check() {
        val at = dest.canonicalPath + "/"
        // A test build writes nowhere but in its own folder.
        if (BuildConfig.TEST_ROOT.isNotEmpty() && !at.startsWith(BuildConfig.TEST_ROOT + "/")) {
            throw CopyFailed(Failure.NOT_ALLOWED)
        }
        if (!isShared(at, app.packageName)) throw CopyFailed(Failure.NOT_ALLOWED)
        if (total > limitFor(free())) throw CopyFailed(Failure.NO_SPACE)
    }

    private fun free() = StatFs(dest.path).availableBytes

    private fun write(item: SaveItem, before: Long): File {
        if (cancelling.isCanceled) throw CopyFailed(Failure.CANCELLED)
        val input = item.copy?.let(::FileInputStream)
            ?: Incoming.open(app, item.uri!!, cancelling).stream
        input.use {
            source = it
            val part = File(dest, TEMP + UUID.randomUUID())
            temp = part
            try {
                var told = 0L
                FileOutputStream(part).use { out ->
                    copyLimited(it, out, limitFor(free()), Failure.NO_SPACE,
                        cancelling::isCanceled) { bytes ->
                        done = before + bytes
                        val now = System.nanoTime() / 1_000_000
                        if (now - told >= TELL_MS) {
                            told = now
                            Work.main.post { if (!ended) onChange?.invoke() }
                        }
                    }
                    out.fd.sync()
                }
                if (cancelling.isCanceled) throw CopyFailed(Failure.CANCELLED)
                return place(part, dest, item.name)
            } finally {
                temp = null
                source = null
                // Gone already if it was renamed.
                part.delete()
            }
        }
    }

    private fun failureOf(e: IOException): Failure = when ((e.cause as? ErrnoException)?.errno) {
        OsConstants.ENOSPC, OsConstants.EDQUOT -> Failure.NO_SPACE
        OsConstants.EFBIG -> Failure.TOO_BIG
        else -> Failure.CANNOT_WRITE
    }

    companion object {
        /** Main thread. */
        var running: SaveJob? = null
            private set

        /** Null while another one runs. */
        fun start(context: Context, items: List<SaveItem>, dest: File): SaveJob? {
            if (running != null) return null
            val job = SaveJob(context.applicationContext, items, dest)
            running = job
            SaveService.begin(context, items.mapNotNull { it.uri })
            Thread(job::run, "blitz-save").start()
            return job
        }
    }
}
