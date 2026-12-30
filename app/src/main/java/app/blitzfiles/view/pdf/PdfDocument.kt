package app.blitzfiles.view.pdf

import android.content.Context
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.Process
import app.blitzfiles.core.Work
import java.util.concurrent.Executors

private const val OPEN_LIMIT_MS = 20_000L
private const val PAGE_LIMIT_MS = 20_000L
/** How often a process that ended while nothing was asked of it is replaced. */
private const val REVIVALS = 1

/** Why a document can't be shown. */
internal enum class PdfFailure { UNREADABLE, DIED, DAMAGED, NEEDS_PASSWORD, UNSUPPORTED }

/**
 * One open file and its process. Work runs on a thread of its own, one thing at a time, and the
 * answers come on the main thread. [failed] is called at most once, after which nothing answers.
 * Nothing is answered after [close].
 */
internal class PdfDocument(
    private val context: Context, private val path: ByteArray,
    private val failed: (PdfFailure) -> Unit,
) {
    private val thread = Executors.newSingleThreadExecutor {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            it.run()
        }, "blitz-pdf")
    }
    @Volatile
    private var session: PdfSession? = null
    @Volatile
    private var closed = false
    private var file: ParcelFileDescriptor? = null
    private val pixels = PdfPixels()
    private var hasPassword = false
    private var revivals = 0

    /** [done] gets the page count. A wrong or missing password calls it with null. */
    fun open(password: String?, done: (Int?) -> Unit) = run(done) {
        val opened = file ?: PdfFiles.open(path)?.also { file = it }
            ?: return@run fail(PdfFailure.UNREADABLE)
        // Kept only as long as this call: the password is never stored.
        hasPassword = password != null
        val current = session?.takeUnless { it.lost } ?: newSession()
        val (status, count) = current.open(opened, password, OPEN_LIMIT_MS)
        when (status) {
            PdfProtocol.OK -> Answer(count)
            PdfProtocol.NEEDS_PASSWORD -> Answer<Int?>(null)
            PdfProtocol.UNSUPPORTED -> fail(PdfFailure.UNSUPPORTED)
            else -> fail(PdfFailure.DAMAGED)
        }
    }

    fun sizes(from: Int, count: Int, done: (IntArray?) -> Unit) = run(done) {
        Answer(alive().sizes(from, count, PAGE_LIMIT_MS))
    }

    /** [done] gets null for a page that can't be drawn. */
    fun render(spec: PdfSpec, done: (Bitmap?) -> Unit) = run(done) {
        val memory = pixels.memory(spec.width, spec.height)
        val drawn = alive().render(spec, memory, PAGE_LIMIT_MS)
        Answer(if (drawn) pixels.bitmap(spec.width, spec.height, hardware = true) else null)
    }

    /** Ends the process at once, which also ends a call that is stuck in it. */
    fun close() {
        if (closed) return
        closed = true
        session?.close()
        thread.execute {
            session?.close()
            file?.close()
            file = null
            pixels.close()
        }
        thread.shutdown()
    }

    private class Answer<T>(val value: T)

    private fun <T> run(done: (T) -> Unit, work: () -> Answer<T>?) {
        if (closed) return
        thread.execute {
            if (closed) return@execute
            PdfGate.begin()
            val answer = try {
                work()
            } catch (e: PdfDied) {
                fail(PdfFailure.DIED)
            } catch (e: Exception) {
                fail(PdfFailure.DIED)
            } catch (e: OutOfMemoryError) {
                fail(PdfFailure.DIED)
            } finally {
                PdfGate.end()
            }
            if (answer != null) Work.main.post { if (!closed) done(answer.value) }
        }
    }

    private fun fail(why: PdfFailure): Nothing? {
        session?.close()
        Work.main.post {
            if (!closed) {
                close()
                failed(why)
            }
        }
        return null
    }

    private fun newSession(): PdfSession {
        val next = PdfSession(context, "view")
        session = next
        // close() may have run between the two.
        if (closed || !next.connect()) throw PdfDied()
        return next
    }

    /**
     * The session with the document open. A process the system ended between two requests is not
     * the file's doing, so it is replaced, but only [REVIVALS] times. A request that ends the
     * process is never repeated.
     */
    private fun alive(): PdfSession {
        session?.takeUnless { it.lost }?.let { return it }
        val opened = file
        if (opened == null || hasPassword || revivals >= REVIVALS) throw PdfDied()
        revivals++
        val next = newSession()
        if (next.open(opened, null, OPEN_LIMIT_MS).first != PdfProtocol.OK) throw PdfDied()
        return next
    }
}
