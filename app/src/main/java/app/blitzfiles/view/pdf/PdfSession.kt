package app.blitzfiles.view.pdf

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import app.blitzfiles.core.Work
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val CONNECT_MS = 5000L
/** How much longer than the service's own limit the app waits before it cuts the line. */
private const val ABORT_MARGIN_MS = 1000L

/** The service's process ended, or could not be reached. */
internal class PdfDied : Exception()

/** Page [page] at [scale] pixels a point, the part of [width] by [height] at [left], [top]. */
internal class PdfSpec(
    val page: Int, val width: Int, val height: Int,
    val scale: Float, val left: Float, val top: Float,
)

/**
 * One connection to a [PdfService] process of its own. Calls block, so never make them on the main
 * thread. Once [lost], it is never bound again: a new session is a new process.
 */
internal class PdfSession(context: Context, kind: String) : ServiceConnection {
    private val context = context.applicationContext
    private val name = "${kind}_${instances.incrementAndGet()}"
    private val connected = CountDownLatch(1)
    @Volatile
    private var binder: IBinder? = null
    private var bound = false
    private var closed = false
    private val abort = Runnable { close() }

    /** The process is gone, or the session was closed. */
    @Volatile
    var lost = false
        private set

    fun connect(): Boolean {
        synchronized(this) {
            if (closed) return false
            if (!bound) {
                bound = true
                val made = context.bindIsolatedService(Intent(context, PdfService::class.java),
                    Context.BIND_AUTO_CREATE, name, context.mainExecutor, this)
                if (!made) connected.countDown()
            }
        }
        connected.await(CONNECT_MS, TimeUnit.MILLISECONDS)
        return binder != null && !lost
    }

    /** Also from the main thread: it ends the process, and with it a call that is stuck. */
    fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            lost = true
            binder = null
            // Unbinding also keeps the system from starting a dead service again.
            if (bound) context.unbindService(this)
        }
        connected.countDown()
    }

    override fun onServiceConnected(component: ComponentName, service: IBinder) {
        binder = service
        connected.countDown()
    }

    override fun onServiceDisconnected(component: ComponentName) = close()

    override fun onBindingDied(component: ComponentName) = close()

    override fun onNullBinding(component: ComponentName) = close()

    /** The status, and the page count if it is [PdfProtocol.OK]. */
    fun open(file: ParcelFileDescriptor, password: String?, limitMs: Long): Pair<Int, Int> =
        call(PdfProtocol.OPEN, limitMs, {
            it.writeFileDescriptor(file.fileDescriptor)
            it.writeString(password)
        }) { status, reply ->
            status to reply.readInt().coerceIn(0, PdfProtocol.MOST_PAGES)
        }

    /** [open] to read text only. */
    fun openText(file: ParcelFileDescriptor, limitMs: Long): Pair<Int, Int> =
        call(PdfProtocol.OPEN_TEXT, limitMs, {
            it.writeFileDescriptor(file.fileDescriptor)
        }) { status, reply ->
            status to reply.readInt().coerceIn(0, PdfProtocol.MOST_PAGES)
        }

    /** The text of a page of the file [openText] opened, or null if it can't be had. */
    fun text(page: Int, mostChars: Int, limitMs: Long): String? =
        call(PdfProtocol.TEXT, limitMs, {
            it.writeInt(page)
            it.writeInt(mostChars)
        }) { status, reply ->
            if (status == PdfProtocol.TOO_BIG) throw PdfDied()
            if (status == PdfProtocol.OK) reply.readString() else null
        }

    /** The title of the file [openText] opened, or "" if it has none. */
    fun title(limitMs: Long): String =
        call(PdfProtocol.TITLE, limitMs, {}) { status, reply ->
            if (status == PdfProtocol.OK) reply.readString().orEmpty() else ""
        }

    /** Width and height in points of pages from [from], in turn; 0 for a page that has none. */
    fun sizes(from: Int, count: Int, limitMs: Long): IntArray? =
        call(PdfProtocol.SIZES, limitMs, {
            it.writeInt(from)
            it.writeInt(count)
        }) { status, reply ->
            if (status != PdfProtocol.OK) return@call null
            val got = reply.readInt().coerceIn(0, count)
            IntArray(got * 2) { reply.readInt().coerceIn(0, PdfProtocol.MOST_POINTS) }
        }

    fun render(spec: PdfSpec, into: SharedMemory, limitMs: Long): Boolean =
        call(PdfProtocol.RENDER, limitMs, {
            it.writeInt(spec.page)
            it.writeInt(spec.width)
            it.writeInt(spec.height)
            it.writeFloat(spec.scale)
            it.writeFloat(spec.left)
            it.writeFloat(spec.top)
            into.writeToParcel(it, 0)
        }) { status, _ -> status == PdfProtocol.OK }

    private inline fun <T> call(
        code: Int, limitMs: Long, write: (Parcel) -> Unit, read: (Int, Parcel) -> T,
    ): T {
        val service = binder ?: throw PdfDied()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        Work.main.postDelayed(abort, limitMs + ABORT_MARGIN_MS)
        try {
            data.writeInterfaceToken(PdfProtocol.NAME)
            data.writeInt(limitMs.toInt())
            write(data)
            if (!service.transact(code, data, reply, 0)) throw PdfDied()
            return read(reply.readInt(), reply)
        } catch (e: PdfDied) {
            close()
            throw e
        } catch (e: Exception) {
            // Dead, or a reply that makes no sense.
            close()
            throw PdfDied()
        } finally {
            Work.main.removeCallbacks(abort)
            data.recycle()
            reply.recycle()
        }
    }

    private companion object {
        val instances = AtomicInteger()
    }
}
