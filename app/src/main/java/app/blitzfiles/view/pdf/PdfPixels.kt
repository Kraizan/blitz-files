package app.blitzfiles.view.pdf

import android.graphics.Bitmap
import android.os.SharedMemory
import android.system.OsConstants

/** The shared memory pixels come back in, and the bitmaps made of them. One thread at a time. */
internal class PdfPixels {
    private var memory: SharedMemory? = null

    /** Memory of at least [width] by [height] pixels. */
    fun memory(width: Int, height: Int): SharedMemory {
        val bytes = width * height * PdfProtocol.BYTES_PER_PIXEL
        memory?.let { if (it.size >= bytes) return it }
        close()
        return SharedMemory.create("pdf", bytes).also { memory = it }
    }

    /** What was drawn into [memory]. With [hardware], drawing it on screen uploads nothing. */
    fun bitmap(width: Int, height: Int, hardware: Boolean): Bitmap? {
        val from = memory ?: return null
        val pixels = from.map(OsConstants.PROT_READ, 0,
            width * height * PdfProtocol.BYTES_PER_PIXEL)
        val bitmap = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                .also { it.copyPixelsFromBuffer(pixels) }
        } finally {
            SharedMemory.unmap(pixels)
        }
        if (!hardware) return bitmap
        val copy = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: return bitmap
        bitmap.recycle()
        return copy
    }

    fun close() {
        memory?.close()
        memory = null
    }
}
