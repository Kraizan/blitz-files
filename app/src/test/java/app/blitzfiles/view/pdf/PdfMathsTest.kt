package app.blitzfiles.view.pdf

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfMathsTest {
    private fun layout() = PageLayout(10).apply {
        reset(3)
        setWidth(100)
        set(0, 2f)
        rebuild()
    }

    @Test fun pagesStandOneUnderAnother() {
        val pages = layout()
        // The others are guessed to be shaped like the first.
        assertEquals(200.0, pages.pageHeight(2), 0.01)
        assertEquals(210.0, pages.top(1), 0.01)
        assertEquals(620.0, pages.height, 0.01)
        assertEquals(0, pages.pageAt(205.0))
        assertEquals(1, pages.pageAt(210.0))
        assertEquals(2, pages.pageAt(9999.0))
    }

    @Test fun whatIsInViewStaysWhenASizeArrives() {
        val pages = layout()
        // Half way down page 2.
        val kept = pages.keeping(310.0) {
            pages.set(0, 1f)
            pages.rebuild()
        }
        assertEquals(1, pages.pageAt(kept))
        assertEquals(0.5, (kept - pages.top(1)) / pages.pageHeight(1), 0.01)
    }

    @Test fun absurdShapesAreHeld() {
        val pages = layout()
        pages.set(1, 10_000f)
        pages.rebuild()
        assertEquals(4000.0, pages.pageHeight(1), 0.01)
    }

    @Test fun oldestGoFirstUntilItFits() {
        val entries = listOf(CacheTrim.Entry("new", 5, 30), CacheTrim.Entry("old", 5, 10),
            CacheTrim.Entry("mid", 5, 20))
        assertEquals(listOf("old"), CacheTrim.excess(entries, 10))
        assertEquals(listOf("old", "mid"), CacheTrim.excess(entries, 9))
        assertTrue(CacheTrim.excess(entries, 15).isEmpty())
    }

    @Test fun aVeryTallPageIsDrawnSmaller() {
        assertArrayEquals(intArrayOf(1000, 1500), RenderMaths.baseSize(1000, 2000, 1.5f))
        val tall = RenderMaths.baseSize(1000, 2000, 40f)
        assertTrue(tall[1] <= 8192 && tall[0].toLong() * tall[1] <= 4_000_000)
    }

    @Test fun onlyWhatIsOnScreen() {
        assertArrayEquals(intArrayOf(0, 0, 100, 200),
            RenderMaths.visiblePart(0.0, 0.0, 1f, 100, 200, 0.0, 100, 500.0))
        assertNull(RenderMaths.visiblePart(0.0, 0.0, 1f, 100, 200, 300.0, 100, 500.0))
    }

    @Test fun shownFirstThenAheadThenBehind() {
        assertArrayEquals(intArrayOf(2, 3, 4, 5, 1), RenderMaths.order(2, 3, 10, true, 2, 1))
        assertArrayEquals(intArrayOf(3, 2, 1, 0, 4), RenderMaths.order(2, 3, 10, false, 2, 1))
        assertArrayEquals(intArrayOf(0), RenderMaths.order(0, 0, 1, true, 2, 1))
    }
}
