package app.blitzfiles.design

import app.blitzfiles.core.Origin
import app.blitzfiles.core.markText
import app.blitzfiles.core.origin
import app.blitzfiles.search.Filters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkTest {
    @Test
    fun marksAreAtMostFourLetters() {
        assertEquals("PDF", markText("a.pdf"))
        assertEquals("DOCX", markText("a.docx"))
        assertNull(markText("a.crdownload"))
        assertNull(markText("README"))
        assertNull(markText(".nomedia"))
        assertNull(markText("a."))
        assertNull(markText("a.\u0915"))
    }

    @Test
    fun chipsKeepTheirOrder() =
        assertEquals(listOf(14, 0, 1, 3, 15, 2, 4, 5), Filters.chips(0).take(8).map { it.first })
}

class OriginTest {
    private val root = "/storage/emulated/0"

    private fun of(path: String) = origin("$root/$path", root)

    @Test
    fun originsComeFromTheFolder() {
        assertEquals(Origin.WHATSAPP,
            of("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/a.pdf").first)
        assertEquals(Origin.CAMERA, of("DCIM/Camera/a.jpg").first)
        assertEquals(Origin.SCREENSHOTS, of("Pictures/Screenshots/a.png").first)
        assertEquals(Origin.DOWNLOADS, of("Download/a.zip").first)
        assertEquals(Origin.FOLDER to "Download/x", of("Download/x/a.zip"))
        assertEquals(Origin.STORAGE, of("a.zip").first)
        assertEquals(Origin.FOLDER to "Documents/Scans", of("Documents/Scans/a.pdf"))
    }
}
