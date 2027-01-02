package app.blitzfiles.view.pdf

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SharedMemory
import app.blitzfiles.R

/**
 * Draws PDFs with [PdfRenderer] in an isolated process: no permissions, no app data, only the file
 * descriptor it is handed. A hostile file can end this process and nothing else. Nothing here may
 * use the app's resources, preferences, files or native library.
 */
class PdfService : Service() {
    private var renderer: PdfRenderer? = null
    private val reader = PdfText()

    private val watchdog by lazy {
        Handler(HandlerThread("pdf-watchdog").apply { start() }.looper)
    }
    private val giveUp = Runnable { Process.killProcess(Process.myPid()) }

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in PdfProtocol.OPEN..PdfProtocol.TITLE || reply == null) {
                return super.onTransact(code, data, reply, flags)
            }
            data.enforceInterface(PdfProtocol.NAME)
            val limit = data.readInt()
            synchronized(this@PdfService) {
                watchdog.postDelayed(giveUp, limit.toLong())
                try {
                    when (code) {
                        PdfProtocol.OPEN -> open(data, reply)
                        PdfProtocol.SIZES -> sizes(data, reply)
                        PdfProtocol.OPEN_TEXT -> reader.open(data, reply)
                        PdfProtocol.TEXT -> reader.text(data, reply)
                        PdfProtocol.TITLE -> reader.title(reply)
                        else -> reply.writeInt(render(data))
                    }
                } finally {
                    watchdog.removeCallbacks(giveUp)
                }
            }
            return true
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    private fun open(data: Parcel, reply: Parcel) {
        val file: ParcelFileDescriptor? = data.readFileDescriptor()
        val password = data.readString()
        renderer?.close()
        renderer = null
        var status = PdfProtocol.OK
        try {
            val opened = if (password != null && Build.VERSION.SDK_INT >= 35) {
                PdfRenderer(file!!, LoadParams.Builder().setPassword(password).build())
            } else {
                PdfRenderer(file!!)
            }
            renderer = opened
        } catch (e: SecurityException) {
            // The platform says which of the two it is only in the message.
            status = if (e.message?.contains("scheme", ignoreCase = true) == true) {
                PdfProtocol.UNSUPPORTED
            } else {
                PdfProtocol.NEEDS_PASSWORD
            }
        } catch (e: Exception) {
            status = PdfProtocol.DAMAGED
        }
        if (status != PdfProtocol.OK) file?.close()
        reply.writeInt(status)
        reply.writeInt(renderer?.pageCount ?: 0)
    }

    private fun sizes(data: Parcel, reply: Parcel) {
        val from = data.readInt()
        val asked = data.readInt()
        val open = renderer
        if (open == null) {
            reply.writeInt(PdfProtocol.FAILED)
            return
        }
        val count = minOf(asked, PdfProtocol.SIZE_BATCH, open.pageCount - from)
        reply.writeInt(PdfProtocol.OK)
        reply.writeInt(maxOf(0, count))
        for (i in from until from + count) {
            // A page that won't open has no size, and is shown blank.
            var width = 0
            var height = 0
            try {
                open.openPage(i).use {
                    width = it.width
                    height = it.height
                }
            } catch (e: RuntimeException) {
                width = 0
            }
            reply.writeInt(width)
            reply.writeInt(height)
        }
    }

    private fun render(data: Parcel): Int {
        val page = data.readInt()
        val width = data.readInt()
        val height = data.readInt()
        val scale = data.readFloat()
        val left = data.readFloat()
        val top = data.readFloat()
        val memory = SharedMemory.CREATOR.createFromParcel(data)
        var bitmap: Bitmap? = null
        try {
            val open = renderer ?: return PdfProtocol.FAILED
            if (width <= 0 || height <= 0 ||
                width.toLong() * height * PdfProtocol.BYTES_PER_PIXEL > memory.size) {
                return PdfProtocol.FAILED
            }
            val drawn = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap = drawn
            drawn.eraseColor(getColor(R.color.paper))
            val transform = Matrix().apply {
                setScale(scale, scale)
                postTranslate(-left, -top)
            }
            open.openPage(page).use {
                it.render(drawn, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
            val pixels = memory.mapReadWrite()
            try {
                drawn.copyPixelsToBuffer(pixels)
            } finally {
                SharedMemory.unmap(pixels)
            }
            return PdfProtocol.OK
        } catch (e: Exception) {
            return PdfProtocol.FAILED
        } catch (e: OutOfMemoryError) {
            return PdfProtocol.FAILED
        } finally {
            bitmap?.recycle()
            memory.close()
        }
    }
}
