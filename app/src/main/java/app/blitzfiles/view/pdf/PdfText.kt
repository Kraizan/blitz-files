package app.blitzfiles.view.pdf

import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ext.SdkExtensions
import android.system.Os
import android.system.OsConstants
import java.io.File

/** The most memory, resident, that reading one file may bring this process to. */
private const val MOST_MEMORY = 384L * 1024 * 1024
/** The extension of Android 12 to 14 that brought the text of pages. */
private const val TEXT_EXTENSION = 13

/** Whether this phone's Android can give the text of a PDF. */
fun pdfTextAvailable(): Boolean = Build.VERSION.SDK_INT >= 35 ||
    Build.VERSION.SDK_INT >= 31 &&
    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION

/** The text side of [PdfService], under the same rules. */
internal class PdfText {
    private var modern: PdfRenderer? = null
    private var older: PdfRendererPreV? = null

    fun open(data: Parcel, reply: Parcel) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val file: ParcelFileDescriptor? = data.readFileDescriptor()
        close()
        var status = PdfProtocol.OK
        var pages = 0
        try {
            if (Build.VERSION.SDK_INT >= 35) {
                pages = PdfRenderer(file!!).also { modern = it }.pageCount
            } else if (Build.VERSION.SDK_INT >= 31 &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION) {
                pages = PdfRendererPreV(file!!).also { older = it }.pageCount
            } else {
                status = PdfProtocol.UNSUPPORTED
            }
        } catch (e: SecurityException) {
            status = PdfProtocol.NEEDS_PASSWORD
        } catch (e: Exception) {
            status = PdfProtocol.DAMAGED
        }
        if (status != PdfProtocol.OK) file?.close()
        reply.writeInt(status)
        reply.writeInt(pages)
    }

    fun text(data: Parcel, reply: Parcel) {
        val page = data.readInt()
        val most = data.readInt().coerceIn(0, PdfProtocol.MOST_PAGE_CHARS)
        val text = StringBuilder()
        var status = PdfProtocol.OK
        try {
            if (Build.VERSION.SDK_INT >= 35) {
                modern!!.openPage(page).use { open ->
                    for (part in open.textContents) add(text, part.text, most)
                }
            } else if (Build.VERSION.SDK_INT >= 31 &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION) {
                older!!.openPage(page).use { open ->
                    for (part in open.textContents) add(text, part.text, most)
                }
            } else {
                status = PdfProtocol.UNSUPPORTED
            }
        } catch (e: Exception) {
            status = PdfProtocol.FAILED
        } catch (e: OutOfMemoryError) {
            status = PdfProtocol.TOO_BIG
        }
        if (status == PdfProtocol.OK && resident() > MOST_MEMORY) status = PdfProtocol.TOO_BIG
        reply.writeInt(status)
        if (status == PdfProtocol.OK) reply.writeString(text.toString())
    }

    private fun add(text: StringBuilder, part: String, most: Int) {
        val room = most - text.length
        if (room <= 0) return
        text.append(part, 0, minOf(part.length, room)).append('\n')
    }

    private fun resident(): Long = try {
        val pages = File("/proc/self/statm").readText().split(' ')[1].toLong()
        pages * Os.sysconf(OsConstants._SC_PAGESIZE)
    } catch (e: Exception) {
        0L
    }

    private fun close() {
        modern?.close()
        modern = null
        if (Build.VERSION.SDK_INT >= 31 &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION) {
            older?.close()
        }
        older = null
    }
}
