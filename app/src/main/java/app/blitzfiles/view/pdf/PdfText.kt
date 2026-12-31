package app.blitzfiles.view.pdf

import android.annotation.SuppressLint
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.content.PdfPageTextContent
import android.graphics.pdf.models.selection.PageSelection
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.os.ext.SdkExtensions
import android.system.Os
import android.system.OsConstants
import app.blitzfiles.documents.DocumentLimits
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
    /** The first page's text as selection counts it, kept from reading it for the title. */
    private var first: String? = null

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
                    val parts = open.textContents
                    if (page == 0) first = joined(parts)
                    for (part in parts) add(text, part.text, most)
                }
            } else if (Build.VERSION.SDK_INT >= 31 &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION) {
                older!!.openPage(page).use { open ->
                    val parts = open.textContents
                    if (page == 0) first = joined(parts)
                    for (part in parts) add(text, part.text, most)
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

    /** Android gives no size of text, but says where any characters of it are drawn. */
    fun title(reply: Parcel) {
        var title = ""
        try {
            val until = SystemClock.elapsedRealtime() + DocumentLimits.TITLE_MS
            val expired = { SystemClock.elapsedRealtime() > until }
            if (Build.VERSION.SDK_INT >= 35) {
                modern!!.openPage(0).use { page ->
                    val text = first ?: joined(page.textContents)
                    title = titleOf(text, page.width.toFloat(), page.height.toFloat(),
                        DocumentLimits.TITLE_LINES, expired) { from, to ->
                        boxes(page.selectContent(SelectionBoundary(from), SelectionBoundary(to)))
                    }
                }
            } else if (Build.VERSION.SDK_INT >= 31 &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION) {
                older!!.openPage(0).use { page ->
                    val text = first ?: joined(page.textContents)
                    title = titleOf(text, page.width.toFloat(), page.height.toFloat(),
                        DocumentLimits.TITLE_LINES, expired) { from, to ->
                        boxes(page.selectContent(SelectionBoundary(from), SelectionBoundary(to)))
                    }
                }
            }
        } catch (e: Exception) {
            title = ""
        } catch (e: OutOfMemoryError) {
            title = ""
        }
        reply.writeInt(PdfProtocol.OK)
        reply.writeString(title)
    }

    @SuppressLint("NewApi") // Only called where the text of pages is available.
    private fun joined(parts: List<PdfPageTextContent>): String {
        val text = StringBuilder()
        for (part in parts) {
            val room = PdfProtocol.MOST_PAGE_CHARS - text.length
            if (room <= 0) break
            text.append(part.text, 0, minOf(part.text.length, room))
        }
        return text.toString()
    }

    @SuppressLint("NewApi") // Only called where the text of pages is available.
    private fun boxes(selection: PageSelection?): List<Box> = selection?.selectedTextContents
        .orEmpty().flatMap { it.bounds }.map { Box(it.left, it.top, it.right, it.bottom) }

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
        first = null
        modern?.close()
        modern = null
        if (Build.VERSION.SDK_INT >= 31 &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION) {
            older?.close()
        }
        older = null
    }
}
