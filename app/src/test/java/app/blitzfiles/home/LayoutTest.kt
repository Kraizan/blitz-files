package app.blitzfiles.home

import app.blitzfiles.design.Frame
import app.blitzfiles.design.Space
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's plan and the other layout numbers, on every size of window the app supports. */
class LayoutTest {
    /** Windows in dp: phones upright, a cover screen, an unfolded one, a small tablet. */
    private val upright = listOf(320 to 568, 360 to 640, 360 to 780, 393 to 851, 412 to 915,
        430 to 932, 344 to 882, 673 to 841, 800 to 1280)

    /** Those, the phones on their side, and each at half height for split screen. */
    private val windows = (upright + upright.take(6).map { it.second to it.first })
        .flatMap { listOf(it, it.first to it.second / 2) }

    private val scales = listOf(1f, 1.3f, 2f)

    /** Views as tall as their text would make them. */
    private class Fake(val density: Float, val scale: Float) : HomeMeasure {
        private fun dp(value: Int) = (value * density + 0.5f).toInt()
        private fun sp(value: Float) = ceil(value * scale * density).toInt()
        override fun name(width: Int) = sp(13f)
        override fun bar(width: Int, folded: Boolean) =
            if (folded) sp(20f) + dp(16) else maxOf(dp(52), sp(32f) + dp(8))
        override fun recentHead() = Heading(sp(11f), dp(18), dp(19))
        override fun cardText() = dp(4) + sp(16f) + sp(14f)
        override fun typesHead() = Heading(sp(14f))
        override fun collection() = maxOf(dp(48), sp(17f) + dp(8))
        override fun type(width: Int, least: Int) = maxOf(least, dp(32) + sp(16f) + sp(14f))
        override fun place(width: Int, least: Int) = maxOf(least, sp(20f) + dp(16))
    }

    private fun each(check: (Int, Int, Float, Float, Boolean) -> Unit) {
        for ((width, height) in windows) for (scale in scales) for (density in listOf(1f, 2.625f)) {
            for (recent in listOf(true, false)) check(width, height, scale, density, recent)
        }
    }

    private fun plan(width: Int, height: Int, scale: Float, density: Float, recent: Boolean): HomePlan {
        // The system's bars and the search field take the rest.
        val viewport = ((height - 144) * density).toInt()
        return homePlan((width * density).toInt(), maxOf(0, viewport), density, scale >= 1.5f,
            recent, Fake(density, scale))
    }

    @Test
    fun nothingOnHomeOverlapsOrLeavesIt() = each { width, height, scale, density, recent ->
        val plan = plan(width, height, scale, density, recent)
        val wide = (width * density).toInt()
        val at = "${width}x$height at $scale, density $density, recent $recent"
        for (box in plan.boxes) {
            assertTrue("$at: $box outside", box.left >= 0 && box.right <= wide &&
                box.top >= 0 && box.bottom <= plan.bottom)
            assertTrue("$at: $box empty", box.width > 0 && box.height > 0)
        }
        val boxes = plan.boxes
        for (i in boxes.indices) for (j in i + 1 until boxes.size) {
            val a = boxes[i]
            val b = boxes[j]
            assertTrue("$at: $a over $b", a.right <= b.left || b.right <= a.left ||
                a.bottom <= b.top || b.bottom <= a.top)
        }
    }

    @Test
    fun whatIsPressedOnHomeIsBigEnough() = each { width, height, scale, density, recent ->
        val plan = plan(width, height, scale, density, recent)
        val least = (Space.TOUCH * density).toInt()
        val pressed = plan.types + plan.places + listOfNotNull(plan.seeAll)
        plan.seeAll?.let { assertTrue("${width}x$height: $it", it.top >= 0) }
        for (box in pressed) {
            assertTrue("${width}x$height at $scale: $box", box.width >= least && box.height >= least)
        }
    }

    @Test
    fun tilesAndPlacesKeepThePageEdges() = each { width, height, scale, density, recent ->
        val plan = plan(width, height, scale, density, recent)
        val edge = (Space.EDGE * density + 0.5f).toInt()
        assertEquals(edge, plan.types.minOf { it.left })
        assertEquals(edge, plan.places[0].left)
        // Columns are whole pixels, so the last may fall short by a few.
        val end = (width * density).toInt() - edge
        assertTrue(end - plan.types.maxOf { it.right } in 0..8)
    }

    @Test
    fun eightTypesShareARowOnlyWithRoom() = each { width, height, scale, density, recent ->
        val plan = plan(width, height, scale, density, recent)
        val row = plan.types.count { it.top == plan.types[0].top }
        if (row == 8) assertTrue(plan.types[0].width >= (80 * density).toInt())
        if (width == 800 && scale < 1.5f) assertEquals(8, row)
    }

    @Test
    fun aPhoneHasItsComfortableHeightsAndScrolls() {
        for ((width, height) in upright.filter { it.second >= 780 && it.first < 600 }) {
            val plan = plan(width, height, 1f, 1f, true)
            assertEquals("${width}x$height", 144, plan.map!!.height)
            assertEquals("${width}x$height", 88, plan.picture)
        }
        // Nothing gives way to the collections.
        val with = homePlan(360, 636, 1f, false, true, Fake(1f, 1f), hasCollections = true)
        assertEquals(144, with.map!!.height)
        assertEquals(88, with.picture)
        assertTrue(with.places.last().bottom > 636)
    }

    @Test
    fun theAppsNameTakesAThinStrip() {
        val plan = plan(360, 780, 1f, 1f, true)
        assertEquals(6, plan.title.top)
        assertEquals(10, plan.free.top - plan.title.bottom)
        assertTrue(plan.free.top <= 32)
        // With the dock's 8, ten over the search field.
        assertEquals(plan.places.last().bottom + 2, plan.bottom)
    }

    @Test
    fun storageTakesARowAndTheBinAndFreeUpSpaceShareOne() {
        for (scale in listOf(1f, 1.3f)) {
            val plan = plan(360, 780, scale, 1f, true)
            val (storage, bin, free) = plan.places
            assertEquals(328, storage.width)
            assertEquals(bin.top, free.top)
            assertEquals(bin.right, free.left)
            assertEquals(listOf(16, 344), listOf(bin.left, free.right))
            assertEquals(storage.height, bin.height)
            assertTrue(bin.top > storage.bottom)
        }
        // A card or drive has a row of its own under internal storage.
        val (storage, card, bin, free) =
            homePlan(360, 636, 1f, false, true, Fake(1f, 1f), placeCount = 4).places
        assertEquals(328, card.width)
        assertTrue(card.top > storage.bottom && bin.top > card.bottom)
        assertEquals(bin.top, free.top)
        // While choosing for another app there is neither, and each has its row.
        val alone = homePlan(360, 636, 1f, false, true, Fake(1f, 1f), placeCount = 2,
            paired = false).places
        assertEquals(listOf(328, 328), alone.map { it.width })
    }

    @Test
    fun theFootOfTheScreenDoesNotCutThroughWords() {
        for (viewport in 560..900) {
            val plan = homePlan(360, viewport, 1f, false, true, Fake(1f, 1f))
            val rows = plan.places
            val pushed = rows[0].top - plan.types.maxOf { it.bottom }
            assertTrue("$viewport: $pushed", pushed in 12..24)
            val middle = rows[0].top + rows[0].height / 2
            // Either above the words, well below them, or too far to be worth a gap.
            assertTrue("$viewport: $middle", viewport <= middle - 10 || viewport >= middle + 10 ||
                viewport - (middle - 10) > 12)
        }
    }

    /** The gaps over and under Recent and over and under File types, and over the places. */
    private fun gaps(plan: HomePlan): List<Int?> {
        val over = plan.map ?: plan.free
        val recent = plan.recentHead
        val types = plan.typesHead
        return listOf(
            recent?.let { it.top - over.bottom },
            recent?.let { plan.recent!!.top - it.bottom },
            types?.let { it.top - (plan.recent ?: over).bottom },
            types?.let { plan.types[0].top - it.bottom },
            plan.places[0].top - plan.types.maxOf { it.bottom })
    }

    @Test
    fun aTallPhoneSpacesHomeByWhatIsSeen() {
        val plan = plan(360, 780, 1f, 1f, true)
        assertEquals(listOf(22, 10, 22, 10, 12), gaps(plan))
        assertEquals(88, plan.picture)
        assertEquals(listOf(null, null, 22, 10, 12), gaps(plan(360, 780, 1f, 1f, false)))
    }

    @Test
    fun everyKindOfWindowKeepsTheSameGaps() {
        // Wide, large text, and a tablet upright.
        for ((width, height, scale) in listOf(Triple(915, 800, 1f), Triple(360, 780, 2f),
            Triple(800, 1280, 1f))) {
            assertEquals("${width}x$height at $scale", listOf(22, 10, 22, 10, 12),
                gaps(plan(width, height, scale, 1f, true)))
        }
        // Recent beside the map.
        val beside = plan(780, 500, 1f, 1f, true)
        assertEquals(beside.map!!.right, beside.recent!!.left)
        assertEquals(10, beside.recent!!.top - beside.recentHead!!.bottom)
        assertEquals(12, gaps(beside)[4])
    }

    @Test
    fun bothHeadingsGiveWayAlikeWhereHeightIsShort() = each { width, height, scale, density, recent ->
        if (width >= 600 || scale >= 1.5f) return@each
        val plan = plan(width, height, scale, density, recent)
        val (over, under, overTypes, underTypes) = gaps(plan)
        if (over != null && overTypes != null) {
            assertEquals("${width}x$height", over, overTypes)
            assertEquals("${width}x$height", under, underTypes)
        }
        assertTrue(plan.picture <= (88 * density + 0.5f).toInt())
    }

    @Test
    fun aDockWithNothingInItTakesNoHeight() {
        // Given what a plain view asks for, it took the screen's: an empty bin was blank.
        assertEquals(0, Space.dockRow(nothing = true, asks = -2))
        assertEquals(-2, Space.dockRow(nothing = false, asks = -2))
    }

    @Test
    fun whatStopsGrowingStaysCentred() {
        for ((width, _) in windows) {
            val side = Space.side(width)
            assertTrue(width - side * 2 <= Space.WIDEST)
            assertEquals(width <= Space.WIDEST, side == 0)
        }
    }

    @Test
    fun aSheetsButtonsStayInsideTheNarrowestWindow() {
        for ((width, _) in windows) for (count in 2..3) {
            val room = width - Frame.SIDE * 2f
            for (at in 0 until count) {
                val part = (room - Frame.PART_GAP * (count - 1)) / count
                assertTrue(part >= Space.TOUCH)
                val shape = Frame.partShape(at, count, part, Frame.PART.toFloat(), Frame.PART_GAP.toFloat())
                assertEquals(4, shape.size)
            }
        }
    }

    @Test
    fun favouritesAndMorePlacesStillFitWithoutOverlap() = each { width, height, scale, density, recent ->
        val wide = (width * density).toInt()
        val viewport = maxOf(0, ((height - 144) * density).toInt())
        for (places in listOf(2, 3, 5)) {
            val plan = homePlan(wide, viewport, density, scale >= 1.5f, recent,
                Favoured(density, scale), hasFavourites = true, placeCount = places)
            val at = "${width}x$height at $scale, density $density, $places places"
            assertEquals(at, places, plan.places.size)
            val boxes = plan.boxes
            for (box in boxes) {
                assertTrue("$at: $box outside", box.left >= 0 && box.right <= wide &&
                    box.top >= 0 && box.bottom <= plan.bottom)
            }
            for (i in boxes.indices) for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val b = boxes[j]
                assertTrue("$at: $a over $b", a.right <= b.left || b.right <= a.left ||
                    a.bottom <= b.top || b.bottom <= a.top)
            }
            val row = plan.favourites!!
            assertTrue(at, plan.types.all { it.top >= row.bottom })
            plan.recent?.let { if (row.left == it.left) assertTrue(at, row.top >= it.bottom) }
            // A favourite never folds the map away.
            val without = homePlan(wide, viewport, density, scale >= 1.5f, recent,
                Favoured(density, scale), placeCount = places)
            assertEquals(at, without.folded, plan.folded)
        }
    }

    private class Favoured(density: Float, scale: Float) : HomeMeasure by Fake(density, scale) {
        private val row = (48 * density).toInt()
        override fun favourite() = row
    }

    @Test
    fun suggestionsStandUnderTheCollectionsAndOverlapNothing() = each { width, height, scale, density, recent ->
        val wide = (width * density).toInt()
        val viewport = maxOf(0, ((height - 144) * density).toInt())
        val plan = homePlan(wide, viewport, density, scale >= 1.5f, recent, Favoured(density, scale),
            true, 3, hasCollections = true, hasSuggestions = true)
        val at = "${width}x$height at $scale, density $density"
        val row = plan.suggestions!!
        assertTrue(at, row.top > plan.collections!!.bottom && row.bottom < plan.favourites!!.top)
        assertTrue(at, plan.boxes.filter { it !== row }.none { overlap(it, row) })
        assertEquals(at, (Space.HEAD * density + 0.5f).toInt(),
            row.top - plan.suggestionsHead!!.bottom)
    }

    /** The row of collections takes its own room under its heading; favourites squeeze nothing. */
    @Test
    fun theCollectionsRowKeepsItsPlaceAndItsGaps() = each { width, height, scale, density, recent ->
        val wide = (width * density).toInt()
        val viewport = maxOf(0, ((height - 144) * density).toInt())
        val measure = Favoured(density, scale)
        val large = scale >= 1.5f
        val bare = homePlan(wide, viewport, density, large, recent, measure, placeCount = 3,
            hasCollections = true)
        val plan = homePlan(wide, viewport, density, large, recent, measure, true, 3,
            hasCollections = true)
        val at = "${width}x$height at $scale, density $density"
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        val row = plan.collections!!
        val head = plan.collectionsHead!!
        assertTrue(at, row.left >= 0 && row.right <= wide && row.height >= 48 * density - 1)
        assertTrue(at, plan.boxes.filter { it !== row }.none { overlap(it, row) })
        // Spaced as Recent is: the same gap under the heading, and a section over it.
        assertEquals(at, dp(Space.HEAD), row.top - head.bottom)
        val over = plan.recent?.takeIf { it.left == head.left }
        if (over != null) assertEquals(at, dp(Space.SECTION), head.top - over.bottom)
        val all = plan.seeCollections!!
        assertTrue(at, all.top >= 0 && all.height >= (Space.TOUCH * density).toInt())
        // Favourites change nothing over them.
        assertEquals(at, bare.map, plan.map)
        assertEquals(at, bare.picture, plan.picture)
        assertEquals(at, bare.folded, plan.folded)
        assertEquals(at, bare.collections, plan.collections)
    }

    @Test
    fun withoutCollectionsThereIsNothingOfThem() {
        val plan = plan(360, 780, 1f, 1f, true)
        assertEquals(listOf(null, null, null),
            listOf(plan.collectionsHead, plan.seeCollections, plan.collections))
    }

    /** A phone's home keeps its gaps and its map's height, and scrolls where that doesn't fit. */
    @Test
    fun nothingIsSqueezedBelowItsLeast() {
        for ((width, height) in upright.filter { it.first < 600 }) for (scale in listOf(1f, 1.3f)) {
            val plan = plan(width, height, scale, 1f, true)
            val at = "${width}x$height at $scale"
            val (over, under, overTypes, underTypes, places) = gaps(plan)
            assertEquals(at, 22 to 10, over to under)
            if (overTypes != null) assertEquals(at, 22 to 10, overTypes to underTypes)
            assertTrue("$at: $places", places!! in 12..24)
            plan.map?.let { assertTrue("$at: ${it.height}", it.height >= 125) }
            if (height - 144 >= 620) assertEquals(at, 88, plan.picture)
        }
    }

    private fun overlap(a: Box, b: Box) =
        a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
}
