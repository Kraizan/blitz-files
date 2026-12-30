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
}

/**
 * Where everything on home goes. A part that is null is left out. A heading's box is its word's
 * ink, and [seeAll] is what is pressed beside the first, which may reach into the gaps.
 */
class HomePlan(
    val title: Box, val free: Box, val map: Box?, val recentHead: Box?, val recent: Box?, val typesHead: Box?,
    val types: List<Box>,
    /** Internal storage, the recycle bin and any other place, in their order: three in one row,
     * else two to a row. */
    val places: List<Box>,
    val cardWidth: Int, val picture: Int, val folded: Boolean, val bottom: Int,
    val seeAll: Box?,
    val favouritesHead: Box? = null, val favourites: Box? = null,
) {
    /** Every part on screen. None overlaps another. */
    val boxes get() = listOfNotNull(title, free, map, recentHead, recent, favouritesHead, favourites,
        typesHead) + places + types
}

private const val TYPES = 8
private const val TYPE_GAP = 4
/** The narrowest a type may be with all eight in one row. */
private const val EIGHT_CELL = 80
private const val WIDE = 600
private const val SHORT = 620
private const val WIDE_SHORT = 560
private const val TALL = 900
/** The least of the gaps where height is short, and the most of a phone's recent pictures. */
private const val LEAST_SECTION = 12
private const val LEAST_HEAD = 6
private const val PICTURE = 88
/** Recent cards' widths, dp: large text, a wide window, a phone. */
private const val LARGE_CARD = 190
private const val WIDE_CARD = 112
internal const val NARROW_CARD = 96
/** Recent pictures' heights, dp. */
private const val PHONE_PICTURE = 80
/** What a phone's pictures have where the map can spare it. */
private const val FULL_PICTURE = 86
private const val WIDE_PICTURE = 92
private const val BESIDE_PICTURE = 52
private const val LEAST_PICTURE = 52
/** The map's heights, dp, and the least it is before it folds away. */
private const val SMALL_CHART = 112
private const val BESIDE_CHART = 64
private const val TALL_CHART = 200
private const val LEAST_CHART = 96
/** Type buttons' and places' least heights, dp. */
private const val TILE = 76
private const val SHORT_TILE = 64
private const val LARGE_TILE = 112
private const val PHONE_PLACE = 52
private const val LARGE_PLACE = 64
/** Over the letters of the app's name and under them, dp. */
private const val OVER_NAME = 6
private const val UNDER_NAME = 10
/** A phone's map that is this high has room for its tall row over two thin ones, dp. */
private const val ENOUGH_CHART = 125
/** The least between a phone's places and the search field, dp; the dock has some of it. */
private const val OVER_FIELD = 10
/** Between the free bar and the map, dp. */
private const val UNDER_BAR = 3

/**
 * Home for a window [width] by [viewport] pixels at [density], with [large] text or not.
 * Spacing, between what is seen, stays the same and the content takes the room: a wide window gets the types in one
 * row; where it is short the gaps give way first, then the recent pictures, then the map, which
 * folds into the bar, and what still doesn't fit scrolls. Nothing here needs Android.
 */
fun homePlan(
    width: Int, viewport: Int, density: Float, large: Boolean, hasRecent: Boolean,
    measure: HomeMeasure, hasFavourites: Boolean = false, placeCount: Int = 2,
): HomePlan = HomePlanner(width, viewport, density, large, hasRecent, measure, hasFavourites,
    placeCount).plan()

/** How the phone's parts give way to each other where the screen is short. */
private class Fitted(
    val bar: Int, val chart: Int, val picture: Int, val folded: Boolean,
    /** Over a heading, under it, and over the places. */
    val above: Int, val below: Int, val apart: Int,
)

private class HomePlanner(
    private val width: Int, private val viewport: Int, private val density: Float,
    private val large: Boolean, private val hasRecent: Boolean, private val measure: HomeMeasure,
    private val hasFavourites: Boolean, private val placeCount: Int,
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

    /** How many places share a row. */
    private val across get() = if (placeCount == 3) 3 else 2

    private val placeWide get() = (inner - gap * (across - 1)) / across

    /** The places, side by side or one over another; returns them and where they end. */
    private fun places(top: Int, least: Int, side: Boolean): Pair<List<Box>, Int> {
        val each = if (side) placeWide else inner
        val columns = if (side) across else 1
        val boxes = ArrayList<Box>(placeCount)
        var y = top
        var end = top
        for (first in 0 until placeCount step columns) {
            val tall = measure.place(each, least)
            for (i in 0 until minOf(columns, placeCount - first)) {
                val x = edge + i * (each + gap)
                boxes.add(Box(x, y, x + each, y + tall))
            }
            end = y + tall
            y = end + gap
        }
        return boxes to end
    }

    private fun largeText(): HomePlan {
        val bar = Box(0, start, width, start + measure.bar(width, true))
        val picture = dp(PICTURE)
        var end = if (!hasRecent) bar.bottom
            else recentAt(0, bar.bottom + section, width, picture, heading)
        if (hasFavourites) end = favouritesAt(end + section, heading)
        val named = typesAt(end + section)
        val (kinds, under) = types(named.bottom + heading, if (wide) 4 else 2, dp(LARGE_TILE))
        val (spots, bottom) = places(under + mid, dp(LARGE_PLACE), wide)
        return HomePlan(title, bar, null, head, recent, named, kinds, spots, dp(LARGE_CARD), picture,
            true, bottom + dp(Space.SMALL), all, favouritesHead, favourites)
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
        val over = minOf(bottom + dp(Space.SMALL) - viewport,
            chart - dp(LEAST_CHART) - measure.mapGrowth())
        if (lower == 0 && !beside && over > 0 && over <= start) return wideWindow(over)
        return HomePlan(title, bar, map, head, recent, named, kinds, spots, dp(WIDE_CARD), picture,
            false, bottom + dp(Space.SMALL), all, favouritesHead, favourites)
    }

    private fun phone(): HomePlan {
        val fitted = fit()
        val between = dp(UNDER_BAR)
        val folded = fitted.folded
        val picture = fitted.picture
        val small = viewport < dp(SHORT)
        val tile = dp(if (small) SHORT_TILE else TILE)
        val place = dp(if (small) Space.TOUCH else PHONE_PLACE)
        val bar = Box(0, start, width, start + fitted.bar)
        val map = if (folded) null
            else Box(0, bar.bottom + between, width, bar.bottom + between + fitted.chart)
        var y = map?.bottom ?: bar.bottom
        if (hasRecent) y = recentAt(0, y + fitted.above, width, picture, fitted.below)
        if (hasFavourites) y = favouritesAt(y + fitted.above, fitted.below)
        val named = if (small) null else typesAt(y + fitted.above)
        y = if (named == null) y + fitted.apart else named.bottom + fitted.below
        val (kinds, under) = types(y, 4, tile)
        val (spots, bottom) = places(under + fitted.apart, place, true)
        return HomePlan(title, bar, map, head, recent, named, kinds, spots, dp(NARROW_CARD), picture, folded,
            bottom + dp(OVER_FIELD - Space.SMALL), all, favouritesHead, favourites)
    }

    /**
     * The phone's heights. The map makes the room for the app's name, down to its least; past
     * that the gaps give way first, then the recent pictures, then the map.
     */
    private fun fit(): Fitted {
        val between = dp(UNDER_BAR)
        val small = viewport < dp(SHORT)
        var picture = dp(if (small) LEAST_PICTURE else PHONE_PICTURE)
        var chart = dp(if (small) SMALL_CHART else MapModel.HEIGHT) + measure.mapGrowth()
        val tile = dp(if (small) SHORT_TILE else TILE)
        val place = dp(if (small) Space.TOUCH else PHONE_PLACE)
        var barTall = measure.bar(width, false)
        val rest = if (hasRecent) measure.recentHead().ink + measure.cardText() else 0
        val cell = (inner - gap * 3) / 4
        val tiles = measure.type(cell, tile) * 2 + gap
        val placeRows = (placeCount + across - 1) / across
        val placeTall = measure.place(placeWide, place) * placeRows + gap * (placeRows - 1)
        // The favourites' own room. They never make the map fold away: home scrolls instead.
        val starred = if (hasFavourites) measure.favouritesHead().ink + measure.favourite() else 0
        val namedTall = if (small) 0 else measure.typesHead().ink
        fun content() = start + barTall + between + chart + rest + (if (hasRecent) picture else 0) +
            namedTall + tiles + placeTall + dp(OVER_FIELD - Space.SMALL) + starred
        // Both headings have the same gaps, and give way by the same amounts. Without the second,
        // the types keep a plain gap over them; the places always have one over them.
        val headings = (if (hasRecent) 1 else 0) + (if (small) 0 else 1) +
            (if (hasFavourites) 1 else 0)
        val plain = if (small) 2 else 1
        val full = headings * (section + heading) + plain * mid
        val least = headings * dp(LEAST_SECTION + LEAST_HEAD) + plain * dp(Space.TIGHT)
        val lacking = content() + full - viewport
        val spared = chart - dp(LEAST_CHART) - measure.mapGrowth()
        chart -= maxOf(0, minOf(lacking, start, spared))
        // What the map has over enough goes to the recent pictures.
        if (hasRecent && lacking > 0) {
            val more = maxOf(0, minOf(chart - dp(ENOUGH_CHART), dp(FULL_PICTURE) - picture))
            picture += more
            chart -= more
        }
        var short = content() + full - viewport
        val keep = if (short <= 0) 1f else maxOf(0f, 1f - short.toFloat() / maxOf(1, full - least))
        fun kept(most: Int, low: Int) = dp(low) + ((most - dp(low)) * keep).toInt()
        val above = kept(section, LEAST_SECTION)
        val below = kept(heading, LEAST_HEAD)
        val apart = kept(mid, Space.TIGHT)
        short = content() + headings * (above + below) + plain * apart - viewport
        if (short > 0 && hasRecent) {
            val less = minOf(short, picture - dp(LEAST_PICTURE))
            picture -= less
            short -= less
        }
        // Short of that, the bar alone stands for the map.
        // Nor do cards' and drives' rows.
        val further = placeTall - measure.place(placeWide, place)
        val kind = (if (hasFavourites) starred + above + below else 0) + further
        val folded = short > kind && chart - (short - kind) < dp(LEAST_CHART)
        if (short > 0 && !folded) chart = maxOf(minOf(chart, dp(LEAST_CHART)), chart - short)
        if (folded) barTall = measure.bar(width, true)
        // What is left over goes to the recent pictures.
        val spare = viewport - content() - headings * (above + below) - plain * apart
        if (spare > 0 && hasRecent) picture += minOf(spare, maxOf(0, dp(PICTURE) - picture))
        return Fitted(barTall, chart, picture, folded, above, below, apart)
    }
}
