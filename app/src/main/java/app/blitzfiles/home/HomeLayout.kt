package app.blitzfiles.home

import app.blitzfiles.design.Space

/** A part's place, pixels. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * A heading, pixels: how high its word's ink is, and how far what is pressed beside it reaches
 * over and under that ink.
 */
class Heading(val ink: Int, val over: Int = 0, val under: Int = 0)

/** How high home's parts turn out, pixels: only their views know. */
interface HomeMeasure {
    /** How high the letters of the app's name are. */
    fun name(width: Int): Int
    fun bar(width: Int, folded: Boolean): Int
    fun recentHead(): Heading
    /** What a recent file's card takes under its picture. */
    fun cardText(): Int
    fun typesHead(): Heading
    fun type(width: Int, least: Int): Int
    fun place(width: Int, least: Int): Int
    fun favouritesHead(): Heading = typesHead()
    /** The height of the row of favourites. */
    fun favourite(): Int = 0
    /** What large text adds to the map's height. */
    fun mapGrowth(): Int = 0
    fun collectionsHead(): Heading = recentHead()
    /** The height of the row of collections, known before the collections are. */
    fun collection(): Int = 0
    fun suggestionsHead(): Heading = recentHead()
    /** The height of the row of suggested collections. */
    fun suggestion(): Int = collection()
}

/**
 * Where everything on home goes. A part that is null is left out. A heading's box is its word's
 * ink, and [seeAll] and [seeCollections] are what is pressed beside theirs, which may reach into
 * the gaps.
 */
class HomePlan(
    val title: Box, val free: Box, val map: Box?, val recentHead: Box?, val recent: Box?, val typesHead: Box?,
    val types: List<Box>,
    /** Internal storage and each card and drive, a row each, then the recycle bin and Free up
     * space, which share one. */
    val places: List<Box>,
    val cardWidth: Int, val picture: Int, val folded: Boolean, val bottom: Int,
    val seeAll: Box?,
    val favouritesHead: Box? = null, val favourites: Box? = null,
    val collectionsHead: Box? = null, val seeCollections: Box? = null,
    val collections: Box? = null,
    val suggestionsHead: Box? = null, val seeSuggestions: Box? = null,
    val suggestions: Box? = null,
) {
    /** Every part on screen. None overlaps another. */
    val boxes get() = listOfNotNull(title, free, map, recentHead, recent, collectionsHead,
        collections, suggestionsHead, suggestions, favouritesHead, favourites, typesHead) + places + types
}

private const val TYPES = 8
private const val TYPE_GAP = 4
/** The narrowest a type may be with all eight in one row. */
private const val EIGHT_CELL = 80
private const val WIDE = 600
private const val SHORT = 620
private const val WIDE_SHORT = 560
private const val TALL = 900
/** The most of a phone's recent pictures. */
private const val PICTURE = 88
/** Recent cards' widths, dp: large text, a wide window, a phone. */
private const val LARGE_CARD = 190
private const val WIDE_CARD = 112
internal const val NARROW_CARD = 96
private const val WIDE_PICTURE = 92
private const val BESIDE_PICTURE = 52
private const val LEAST_PICTURE = 52
/** The map's heights, dp. */
private const val BESIDE_CHART = 64
private const val TALL_CHART = 200
/** A wide window's least, dp. */
private const val WIDE_LEAST_CHART = 96
/** Type buttons' and places' least heights, dp. */
private const val TILE = 76
private const val SHORT_TILE = 64
private const val LARGE_TILE = 112
private const val PHONE_PLACE = 52
private const val LARGE_PLACE = 64
/** Over the letters of the app's name and under them, dp. */
private const val OVER_NAME = 6
private const val UNDER_NAME = 10
/** A small phone's map needs this for its tall row over two thin ones with the words clear of
 * the edges, dp. It is never lower. */
private const val ENOUGH_CHART = 125
/** The least between a phone's places and the search field, dp; the dock has some of it. */
private const val OVER_FIELD = 10
/** Between the free bar and the map, dp. */
private const val UNDER_BAR = 3
/** The most a gap grows so that the screen's foot doesn't cut through a line of words, dp. */
private const val NUDGE = 12
/** Half of what a line of words takes in a button, about, dp. */
private const val WORDS_HALF = 10

/**
 * Home for a window [width] by [viewport] pixels at [density], with [large] text or not.
 * Spacing, between what is seen, stays the same and the content takes the room: a wide window gets
 * the types in one row. A phone keeps its comfortable heights and scrolls to what doesn't fit; a
 * window too short for a map folds it into the bar.
 * Nothing here needs Android.
 */
fun homePlan(
    width: Int, viewport: Int, density: Float, large: Boolean, hasRecent: Boolean,
    measure: HomeMeasure, hasFavourites: Boolean = false, placeCount: Int = 3,
    hasCollections: Boolean = false, paired: Boolean = true, hasSuggestions: Boolean = false,
): HomePlan = HomePlanner(width, viewport, density, large, hasRecent, measure, hasFavourites,
    placeCount, hasCollections, paired, hasSuggestions).plan()

private class HomePlanner(
    private val width: Int, private val viewport: Int, private val density: Float,
    private val large: Boolean, private val hasRecent: Boolean, private val measure: HomeMeasure,
    private val hasFavourites: Boolean, private val placeCount: Int,
    private val hasCollections: Boolean,
    /** The last two places share a row. */
    private val paired: Boolean,
    private val hasSuggestions: Boolean,
) {
    private fun dp(value: Int) = (value * density + 0.5f).toInt()
    private val edge = dp(Space.EDGE)
    private val gap = dp(TYPE_GAP)
    private val inner = width - edge * 2
    private val wide = width >= dp(WIDE)
    private val eight = wide && !large && (inner - gap * (TYPES - 1)) / TYPES >= dp(EIGHT_CELL)
    private val section = dp(Space.SECTION)
    private val heading = dp(Space.HEAD)
    private val mid = dp(Space.MID)

    private val title = Box(0, dp(OVER_NAME), width, dp(OVER_NAME) + measure.name(width))
    /** Where what is under the app's name starts. */
    private val start = title.bottom + dp(UNDER_NAME)

    private var head: Box? = null
    private var all: Box? = null
    private var recent: Box? = null
    private var favouritesHead: Box? = null
    private var favourites: Box? = null

    private var collectionsHead: Box? = null
    private var allCollections: Box? = null
    private var collections: Box? = null

    private var suggestionsHead: Box? = null
    private var allSuggestions: Box? = null
    private var suggestions: Box? = null

    /** The suggestions and their heading, as [recentAt]; returns where they end. */
    private fun suggestionsAt(top: Int): Int {
        val beside = measure.suggestionsHead()
        val ink = Box(0, top, width, top + beside.ink)
        suggestionsHead = ink
        allSuggestions = Box(0, ink.top - beside.over, width, ink.bottom + beside.under)
        val end = ink.bottom + heading + measure.suggestion()
        suggestions = Box(0, ink.bottom + heading, width, end)
        return end
    }

    /** The collections and their heading, as [recentAt]; returns where they end. */
    private fun collectionsAt(top: Int): Int {
        val beside = measure.collectionsHead()
        val ink = Box(0, top, width, top + beside.ink)
        collectionsHead = ink
        allCollections = Box(0, ink.top - beside.over, width, ink.bottom + beside.under)
        val end = ink.bottom + heading + measure.collection()
        collections = Box(0, ink.bottom + heading, width, end)
        return end
    }

    /** The favourites and their heading, whose ink starts at [top]; returns where they end. */
    private fun favouritesAt(top: Int, under: Int): Int {
        val ink = Box(0, top, width, top + measure.favouritesHead().ink)
        favouritesHead = ink
        val end = ink.bottom + under + measure.favourite()
        favourites = Box(0, ink.bottom + under, width, end)
        return end
    }

    fun plan() = if (large) largeText() else if (wide) wideWindow() else phone()

    private fun types(top: Int, columns: Int, least: Int): Pair<List<Box>, Int> {
        val cell = (inner - gap * (columns - 1)) / columns
        var y = top
        val boxes = ArrayList<Box>(TYPES)
        for (first in 0 until TYPES step columns) {
            val tall = measure.type(cell, least)
            for (i in 0 until minOf(columns, TYPES - first)) {
                val x = edge + i * (cell + gap)
                boxes.add(Box(x, y, x + cell, y + tall))
            }
            y += tall + gap
        }
        return boxes to y - gap
    }

    /**
     * The recent files and their heading, whose ink starts at [top]; returns where they end.
     * [under] is the gap between the two.
     */
    private fun recentAt(left: Int, top: Int, wide: Int, picture: Int, under: Int): Int {
        val heading = measure.recentHead()
        val ink = Box(left, top, left + wide, top + heading.ink)
        head = ink
        all = Box(left, ink.top - heading.over, left + wide, ink.bottom + heading.under)
        val end = ink.bottom + under + picture + measure.cardText()
        recent = Box(left, ink.bottom + under, left + wide, end)
        return end
    }

    private fun typesAt(top: Int) = Box(0, top, width, top + measure.typesHead().ink)

    /**
     * The places, a row each, the last two sharing one side by side if they are a pair and there
     * is [side] to side room; returns them and where they end.
     */
    private fun places(top: Int, least: Int, side: Boolean): Pair<List<Box>, Int> {
        val pair = if (side && paired && placeCount >= 3) 2 else 0
        val boxes = ArrayList<Box>(placeCount)
        var y = top
        var end = top
        for (i in 0 until placeCount - pair) {
            end = y + measure.place(inner, least)
            boxes.add(Box(edge, y, edge + inner, end))
            y = end + gap
        }
        if (pair > 0) {
            // Side by side with nothing between: the slanted cut in each makes the gap.
            val half = inner / 2
            end = y + measure.place(half, least)
            boxes.add(Box(edge, y, edge + half, end))
            boxes.add(Box(edge + half, y, edge + inner, end))
        }
        return boxes to end
    }

    private fun largeText(): HomePlan {
        val bar = Box(0, start, width, start + measure.bar(width, true))
        val picture = dp(PICTURE)
        var end = if (!hasRecent) bar.bottom
            else recentAt(0, bar.bottom + section, width, picture, heading)
        if (hasCollections) end = collectionsAt(end + section)
        if (hasSuggestions) end = suggestionsAt(end + section)
        if (hasFavourites) end = favouritesAt(end + section, heading)
        val named = typesAt(end + section)
        val (kinds, under) = types(named.bottom + heading, if (wide) 4 else 2, dp(LARGE_TILE))
        val (spots, bottom) = places(under + mid, dp(LARGE_PLACE), true)
        return HomePlan(title, bar, null, head, recent, named, kinds, spots, dp(LARGE_CARD), picture,
            true, bottom + dp(Space.SMALL), all, favouritesHead, favourites,
            collectionsHead, allCollections, collections,
            suggestionsHead, allSuggestions, suggestions)
    }

    /** With the map [lower] than it is by itself, to make the title's room. */
    private fun wideWindow(lower: Int = 0): HomePlan {
        val top = start
        val between = dp(UNDER_BAR)

        // Where there's little height, the recent files stand beside the map.
        val beside = viewport < dp(WIDE_SHORT) && hasRecent
        val left = if (beside) width / 2 else width
        val picture = dp(if (beside) BESIDE_PICTURE else WIDE_PICTURE)
        val chart = dp(if (beside) BESIDE_CHART
            else if (viewport >= dp(TALL)) TALL_CHART else MapModel.HEIGHT) +
            measure.mapGrowth() - lower
        val bar = Box(0, top, left, top + measure.bar(left, false))
        val map = Box(0, bar.bottom + between, left, bar.bottom + between + chart)
        var y = map.bottom
        // Beside the map, the heading starts level with the bar.
        y = if (beside) maxOf(y, recentAt(left, top, width - left, picture, heading))
            else if (hasRecent) recentAt(0, y + section, width, picture, heading)
            else y
        if (hasCollections) y = collectionsAt(y + section)
        if (hasSuggestions) y = suggestionsAt(y + section)
        if (hasFavourites) y = favouritesAt(y + section, heading)
        var named: Box? = null
        if (viewport >= dp(SHORT)) {
            named = typesAt(y + section)
            y = named.bottom + heading
        } else {
            y += mid
        }
        val (kinds, under) = types(y, if (eight) TYPES else 4, dp(if (beside) SHORT_TILE else TILE))
        val (spots, bottom) = places(under + mid, dp(Space.TOUCH), true)
        // The rows of collections and favourites are scrolled to; the map doesn't give way to them.
        var rows = 0
        if (hasCollections) {
            rows += section + measure.collectionsHead().ink + heading + measure.collection()
        }
        if (hasSuggestions) {
            rows += section + measure.suggestionsHead().ink + heading + measure.suggestion()
        }
        if (hasFavourites) {
            rows += section + measure.favouritesHead().ink + heading + measure.favourite()
        }
        val over = minOf(bottom + dp(Space.SMALL) - rows - viewport,
            chart - dp(WIDE_LEAST_CHART) - measure.mapGrowth())
        if (lower == 0 && !beside && over > 0 && over <= start) return wideWindow(over)
        return HomePlan(title, bar, map, head, recent, named, kinds, spots, dp(WIDE_CARD), picture,
            false, bottom + dp(Space.SMALL), all, favouritesHead, favourites,
            collectionsHead, allCollections, collections,
            suggestionsHead, allSuggestions, suggestions)
    }

    private fun phone(): HomePlan {
        val between = dp(UNDER_BAR)
        val small = viewport < dp(SHORT)
        // Too short a window for a map at all: the bar alone stands for it.
        val folded = viewport < dp(Space.SHORT)
        val picture = dp(if (small) LEAST_PICTURE else PICTURE)
        val chart = dp(if (small) ENOUGH_CHART else MapModel.HEIGHT) + measure.mapGrowth()
        val tile = dp(if (small) SHORT_TILE else TILE)
        val place = dp(if (small) Space.TOUCH else PHONE_PLACE)
        val bar = Box(0, start, width, start + measure.bar(width, folded))
        val map = if (folded) null
            else Box(0, bar.bottom + between, width, bar.bottom + between + chart)
        var y = map?.bottom ?: bar.bottom
        if (hasRecent) y = recentAt(0, y + section, width, picture, heading)
        if (hasCollections) y = collectionsAt(y + section)
        if (hasSuggestions) y = suggestionsAt(y + section)
        if (hasFavourites) y = favouritesAt(y + section, heading)
        var named = if (small) null else typesAt(y + section)
        y = if (named == null) y + mid else named.bottom + heading
        var (kinds, under) = types(y, 4, tile)
        // A tile's name and count are in its lower half.
        var push = nudge(kinds, lower = true)
        if (push > 0) {
            named = named?.let { Box(it.left, it.top + push, it.right, it.bottom + push) }
            kinds = kinds.map { Box(it.left, it.top + push, it.right, it.bottom + push) }
            under += push
        }
        var (spots, bottom) = places(under + mid, place, true)
        push = nudge(spots, lower = false)
        if (push > 0) {
            spots = spots.map { Box(it.left, it.top + push, it.right, it.bottom + push) }
            bottom += push
        }
        return HomePlan(title, bar, map, head, recent, named, kinds, spots, dp(NARROW_CARD), picture,
            folded, bottom + dp(OVER_FIELD - Space.SMALL), all, favouritesHead, favourites,
            collectionsHead, allCollections, collections,
            suggestionsHead, allSuggestions, suggestions)
    }

    /**
     * How much further down [boxes] go so that the foot of the screen passes above their words
     * and not through them: nothing, unless a little is enough.
     */
    private fun nudge(boxes: List<Box>, lower: Boolean): Int {
        for (box in boxes) {
            val from = if (lower) box.top + box.height / 2 - dp(4)
                else box.top + box.height / 2 - dp(WORDS_HALF)
            val to = if (lower) box.bottom - dp(8) else box.top + box.height / 2 + dp(WORDS_HALF)
            if (viewport <= from || viewport >= to) continue
            val push = viewport - from
            return if (push <= dp(NUDGE)) push else 0
        }
        return 0
    }
}
