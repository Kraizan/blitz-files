package app.blitzfiles.view

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrientationTest {
    /** Where EXIF says a stored point is seen, written out independently of the matrix. */
    private fun seen(way: Int, x: Int, y: Int, w: Int, h: Int) = when (way) {
        1 -> x to y
        2 -> w - x to y
        3 -> w - x to h - y
        4 -> x to h - y
        5 -> y to x
        6 -> h - y to x
        7 -> h - y to w - x
        else -> y to w - x
    }

    @Test fun matrixAndTileRectanglesAgreeForAllEightWays() {
        val w = 400
        val h = 300
        for (way in 1..8) {
            val turn = Orientation(way, w, h)
            val m = turn.matrix()
            val x = 30
            val y = 70
            val expected = seen(way, x, y, w, h)
            assertEquals("way $way x", expected.first.toFloat(), m[0] * x + m[1] * y + m[2])
            assertEquals("way $way y", expected.second.toFloat(), m[3] * x + m[4] * y + m[5])
            assertEquals(if (way >= 5) h else w, turn.width)
            val raw = IntArray(4)
            turn.toRaw(10, 20, 110, 70, raw)
            assertTrue("way $way inside", raw[0] >= 0 && raw[1] >= 0 && raw[2] <= w && raw[3] <= h)
            val a = seen(way, raw[0], raw[1], w, h)
            val b = seen(way, raw[2], raw[3], w, h)
            assertArrayEquals("way $way", intArrayOf(10, 20, 110, 70), intArrayOf(
                minOf(a.first, b.first), minOf(a.second, b.second),
                maxOf(a.first, b.first), maxOf(a.second, b.second)))
        }
    }

    @Test fun anUnknownWayIsUpright() {
        assertEquals(400, Orientation(0, 400, 300).width)
        assertEquals(400, Orientation(9, 400, 300).width)
    }
}

class TilesTest {
    @Test fun sampleKeepsAPixelForEveryScreenPixel() {
        assertEquals(1, sampleFor(4000, 8000f))
        assertEquals(1, sampleFor(4000, 2100f))
        assertEquals(2, sampleFor(4000, 2000f))
        assertEquals(4, sampleFor(8000, 1080f))
    }

    @Test fun onlyWhatShowsNearestTheMiddleFirst() {
        val into = ArrayList<Tile>()
        // 4000x3000 at 1:1, the middle of a 1000x2000 view on the photo's middle.
        visibleTiles(4000, 3000, Box(-1500f, -500f, 4000f, 3000f), 1000f, 2000f, 48, into)
        assertTrue(into.all { it.sample == 1 && it.left < 2500 && it.left + it.span > 1500 })
        assertTrue(into.all { it.top < 2500 && it.top + it.span > 500 })
        assertEquals(3 * 5, into.size)
        val first = into.first()
        assertTrue(2000 in first.left - 256..first.left + 768)
        visibleTiles(4000, 3000, Box(-1500f, -500f, 4000f, 3000f), 1000f, 2000f, 4, into)
        assertEquals(4, into.size)
    }

    @Test fun nothingOffScreen() {
        val into = ArrayList<Tile>()
        visibleTiles(4000, 3000, Box(2000f, 0f, 4000f, 3000f), 1000f, 2000f, 48, into)
        assertTrue(into.isEmpty())
    }
}

class CameraTest {
    private val camera = Camera(1000f, 2000f, 4000f, 3000f)

    @Test fun fittedAndOneToOne() {
        assertEquals(0.25f, camera.fit)
        assertEquals(4f, camera.oneToOne)
        assertEquals(4f, camera.doubleTapZoom)
        assertEquals(Box(0f, 625f, 1000f, 750f), camera.box(1f, 0f, 0f))
    }

    @Test fun whatIsUnderTheFingerStays() {
        val shift = camera.shiftAbout(700f, 500f, 0f, 1f, 4f)
        // The point 200 right of the middle is 800 right of the photo's middle afterwards.
        assertEquals(700f, 500f + shift + 200f * 4)
    }

    @Test fun neverPastTheEdge() {
        assertEquals(0f, camera.clampY(50f, 1f))
        assertEquals(1500f, camera.clampX(9000f, 4f))
    }

    @Test fun croppedAndCovering() {
        assertEquals(Box(25f, 0f, 50f, 50f), cropWithin(Box(0f, 0f, 100f, 50f), 2f, 1f))
        assertEquals(Box(-25f, 0f, 100f, 50f), coverOf(Box(0f, 0f, 50f, 50f), 2f))
    }
}

class AlbumTest {
    private fun album(at: Int) = Album(listOf("a", "b", "c"), at)

    @Test fun fillKeepsTheShownOne() {
        val one = Album(listOf("b"), 0)
        one.fill(listOf("a", "b", "c"))
        assertEquals("b", one.current)
        assertEquals(1, one.index)
        one.fill(listOf("x", "y"))
        assertEquals(3, one.count)
    }

    @Test fun deleteGoesOnToTheNextAndUndoComesBack() {
        val album = album(1)
        assertTrue(album.remove("b"))
        assertEquals("c", album.current)
        assertTrue(album.restore("b"))
        assertEquals("b", album.current)
        assertEquals(listOf("a", "b", "c"), (-1..1).map { album.at(it) })
        assertFalse(album.restore("zz"))
    }

    @Test fun deleteTheLastHasNothingAfter() {
        assertFalse(album(2).remove("c"))
    }

    @Test fun wantedInTheDirectionGone() {
        assertArrayEquals(intArrayOf(0, 1, -1), wantedOffsets(1, 3, true))
        assertArrayEquals(intArrayOf(0, -1, 1), wantedOffsets(1, 3, false))
        assertArrayEquals(intArrayOf(0, 1), wantedOffsets(0, 3, true))
        assertArrayEquals(intArrayOf(0), wantedOffsets(0, 1, true))
    }

    @Test fun theShownOneIsDecodedFirst() {
        val wanted = listOf(1, 2, 3)
        assertEquals(1, nextToLoad(wanted, { false }, { false }))
        assertEquals(null, nextToLoad(wanted, { false }, { it == 1 }))
        assertEquals(2, nextToLoad(wanted, { it == 1 }, { false }))
        assertEquals(3, nextToLoad(wanted, { it == 1 }, { it == 2 }))
    }
}

class PhotoGesturesTest {
    private val ms = 1_000_000L

    private fun gestures(zoom: Float = 1f) = PhotoGestures(10f, 200f).apply {
        camera = Camera(1000f, 2000f, 4000f, 3000f)
        this.zoom = zoom
        hasNext = true
        hasPrevious = true
    }

    /** A finger from [from] by [byX], [byY] over [time] milliseconds. */
    private fun PhotoGestures.drag(byX: Float, byY: Float, time: Long = 1000): Release {
        down(500f, 1000f, 0)
        for (i in 1..20) move(500 + byX * i / 20, 1000 + byY * i / 20, time * ms * i / 20)
        return up(time * ms)
    }

    @Test fun aStillFingerTaps() = assertEquals(Release.TAP, gestures().drag(2f, 2f))

    @Test fun farTurnsShortStays() {
        assertEquals(Release.NEXT, gestures().drag(-600f, 0f))
        assertEquals(Release.PREVIOUS, gestures().drag(600f, 0f))
        assertEquals(Release.SETTLE, gestures().drag(-100f, 0f))
    }

    @Test fun aFlingTurns() = assertEquals(Release.NEXT, gestures().drag(-100f, 0f, 100))

    @Test fun nowhereToGoStays() {
        val alone = gestures().apply { hasNext = false }
        assertEquals(Release.SETTLE, alone.drag(-600f, 0f))
    }

    @Test fun dragDownCloses() {
        assertEquals(Release.CLOSE, gestures().drag(0f, 500f))
        assertEquals(Release.SETTLE, gestures().drag(0f, 100f))
    }

    @Test fun aZoomedPhotoPansAndTurnsOnlyFromItsEdge() {
        val zoomed = gestures(4f)
        zoomed.drag(-300f, 0f)
        assertEquals(-300f, zoomed.x)
        assertEquals(0f, zoomed.page)
        zoomed.x = -zoomed.camera.mostX(4f)
        assertEquals(Release.NEXT, zoomed.drag(-600f, 0f))
    }

    @Test fun pinchKeepsWithinLimits() {
        val pinched = gestures()
        pinched.down(400f, 1000f, 0)
        pinched.pinchStart(500f, 1000f, 100f)
        pinched.pinch(500f, 1000f, 100_000f)
        assertEquals(pinched.camera.most, pinched.zoom)
        pinched.pinch(500f, 1000f, 1f)
        assertTrue(pinched.zoom < 1f && pinched.zoom > 0.5f)
        pinched.from(500f, 1000f)
        assertEquals(Release.SETTLE, pinched.up(10 * ms))
    }
}
