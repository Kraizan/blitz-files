package app.blitzfiles.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailTest {
    @Test
    fun aMissingOrStalePreviewIsAskedOfAndroid() {
        assertEquals(ThumbSource.READY, thumbSource(7, 2000, 1000))
        assertEquals(ThumbSource.READY, thumbSource(7, 1000, 1000))
        assertEquals(ThumbSource.ANDROID, thumbSource(7, 0, 1000))
        assertEquals(ThumbSource.ANDROID, thumbSource(7, 999, 1000))
        assertEquals(ThumbSource.ORIGINAL, thumbSource(-1, 2000, 1000))
    }

    @Test
    fun aPreviewSmallerThanItsCellEitherWayIsOnlyTheFirstStep() {
        assertTrue(coversCell(537, 743, 330, 330))
        assertTrue(coversCell(537, 743, 537, 420))
        assertFalse(coversCell(537, 743, 1080, 420))
        assertFalse(coversCell(537, 150, 330, 330))
    }

    @Test
    fun idsAreFoundByPath() {
        val builder = MediaIds.Builder()
        for (i in 0 until 3000) builder.add("/s/DCIM/IMG_$i.jpg", i.toLong())
        val chars = "/s/Movies/a.mp4 and more".toCharArray()
        builder.add(chars, 15, 9000)
        val ids = builder.build()
        for (i in 0 until 3000) assertEquals(i.toLong(), ids.find("/s/DCIM/IMG_$i.jpg"))
        assertEquals(9000L, ids.find("/s/Movies/a.mp4"))
        assertEquals(-1L, ids.find("/s/DCIM/IMG_3000.jpg"))
        assertEquals(-1L, MediaIds.Builder().build().find("/s/a.jpg"))
    }

    private val queue = ThumbQueue<ThumbQueue.Item>()

    private fun items(vararg keys: String, visible: Boolean = true) =
        keys.map { key -> ThumbQueue.Item(key).also { it.visible = visible } }

    private fun next(slow: Boolean = false) = queue.take(slow)?.key

    @Test
    fun theNewestRangeComesFirstAndWhatLeftItIsDropped() {
        val list = Any()
        queue.replace(Any(), items("card"), first = false)
        queue.replace(list, items("1", "2", "3"), first = true)
        val running = queue.take(false)!!
        assertEquals("1", running.key)
        // Scrolled on: 1 has gone, 3 and 4 are on screen.
        assertEquals(listOf(running), queue.replace(list, items("3", "4"), first = true))
        assertFalse(queue.done(running))
        assertEquals("3", next())
        assertEquals("4", next())
        assertEquals("card", next())
        assertNull(next())
    }

    @Test
    fun aWantBeingMadeIsKept() {
        val list = Any()
        queue.replace(list, items("1"), first = true)
        val running = queue.take(false)!!
        assertTrue(queue.replace(list, items("0", "1"), first = true).isEmpty())
        assertEquals("0", next())
        assertNull(next())
        assertTrue(queue.done(running))
    }

    @Test
    fun theSlowLaneMakesOnlyWhatIsSeenUntilTheListRests() {
        val list = Any()
        queue.replace(list, items("seen") + items("ahead", visible = false), first = true)
        queue.idle = false
        assertNull(next(slow = true))
        repeat(2) { queue.toSlow(queue.take(false)!!) }
        assertEquals("seen", next(slow = true))
        assertNull(next(slow = true))
        queue.idle = true
        assertEquals("ahead", next(slow = true))
    }

    /** Sends [items] to the slow lane, as the quick one does; those [soft] have a picture up. */
    private fun slowed(owner: Any, items: List<ThumbQueue.Item>, soft: Set<String> = emptySet()) {
        queue.replace(owner, items, first = true)
        repeat(items.size) {
            val item = queue.take(false)!!
            item.shown = item.key in soft
            queue.toSlow(item)
        }
    }

    @Test
    fun blankCellsOnScreenComeBeforeSoftOnesAndThoseBeforeWhatIsAhead() {
        slowed(Any(), items("card"))
        slowed(Any(), items("soft", "blank") + items("aheadSoft", "ahead", visible = false),
            soft = setOf("soft", "aheadSoft"))
        assertEquals(listOf("blank", "card", "soft", "ahead", "aheadSoft", null),
            List(6) { next(slow = true) })
    }

    @Test
    fun aSoftPictureSentBackWaitsForTheBlankOnes() {
        slowed(Any(), items("1", "2"))
        val first = queue.take(true)!!
        first.shown = true
        queue.toSlow(first)
        assertEquals("2", next(slow = true))
        assertEquals("1", next(slow = true))
    }

    @Test
    fun whatScrolledIntoSightGoesAheadOfWhatWasAlreadyAhead() {
        val list = Any()
        slowed(list, items("1") + items("2", "3", visible = false))
        queue.replace(list, items("3") + items("2", visible = false), first = true)
        assertEquals("3", next(slow = true))
    }

    @Test
    fun leavingTheScreenDropsOnlyWhatIsAhead() {
        val list = Any()
        queue.replace(list, items("seen") + items("running", "waiting", visible = false),
            first = true)
        queue.take(false)
        val running = queue.take(false)!!
        assertEquals(listOf(running), queue.dropHidden())
        assertFalse(queue.done(running))
        assertNull(next())
    }

    @Test
    fun anEmbeddedThumbnailMustShowTheWholePicture() {
        assertTrue(sameShape(512, 384, 4000, 3000))
        assertTrue(sameShape(160, 120, 8160, 6120))
        // Black bars round a 16:9 picture.
        assertFalse(sameShape(160, 120, 4000, 2250))
        assertFalse(sameShape(160, 120, -1, -1))
    }
}
