package app.blitzfiles.home

import app.blitzfiles.design.Style

/*
 * Where the words and outlines of the free bar and the storage map go, in dp. Plain arithmetic:
 * the views draw what this says, and tests check it.
 */

enum class Face { DISPLAY, BOLD, MEDIUM, REGULAR }

/** The kinds of text in the two, with their sizes in sp. */
enum class Type(val sp: Float, val face: Face) {
    AREA_TALL_NAME(14f, Face.DISPLAY),
    AREA_FIGURE(18f, Face.DISPLAY),
    AREA_UNIT(12f, Face.DISPLAY),
    /** The display face a step smaller, for a high area too narrow for the full size. */
    AREA_MID_NAME(13f, Face.DISPLAY),
    AREA_MID_FIGURE(15f, Face.DISPLAY),
    AREA_MID_UNIT(10f, Face.DISPLAY),
    AREA_NAME(12f, Face.BOLD),
    AREA_VALUE(12f, Face.MEDIUM),
    AREA_SMALLER(11f, Face.BOLD),
    AREA_SMALLER_VALUE(11f, Face.MEDIUM),
    FREE_FIGURE(28f, Face.DISPLAY),
    FREE_TOTAL(14f, Face.REGULAR),
    FREE_ALMOST(14f, Face.BOLD),
}

/** The face and size of the unit after a figure of this type. */
val Type.unit get() = if (this == Type.AREA_MID_FIGURE) Type.AREA_MID_UNIT else Type.AREA_UNIT

/** What measures text, all in dp. */
interface Ink {
    fun width(text: String, type: Type): Float
    fun ascent(type: Type): Float
    fun descent(type: Type): Float

    /** How many dp [value] sp are. */
    fun sp(value: Float): Float
}

/** [text] from [x], or up to it if [atEnd]. [unit] follows it, small. */
data class Word(
    val text: String, val x: Float, val baseline: Float, val type: Type,
    val atEnd: Boolean = false, val unit: String = "",
)

/** How far an area's words start from the screen's edge, and from the middle of a cut. */
private const val EDGE = 10f
private const val AFTER_TALL = 6f
private const val AFTER_SMALL = 5.5f
/** What words keep between themselves and a slanted edge. */
private const val CLEAR = 8f
/** Between a small area's name and its size. */
private const val LINES = 2f
/** Between the name and the size where they share a line. */
const val AFTER_NAME = 6f
const val MAP_GAP = 3f
/** What words keep over and under themselves, from the line's own box to the area's edge. */
const val PAD = 8f
/** From a large name's baseline to its figure's, as a part of the figure's text size. */
private const val FIGURE_STEP = 4f / 3
/** What a name needs beyond its own width and the clearances. */
private const val SPARE = 2f
/** The least height of a row of the map. */
private const val LOW_ROW = 34f

/** From the large name's baseline to the figure's, which grows as the figure does. */
private fun figureStep(ink: Ink) = ink.sp(Type.AREA_FIGURE.sp) * FIGURE_STEP

/** How high the large name over its figure is, line boxes and all. */
private fun tallWords(ink: Ink) = ink.ascent(Type.AREA_TALL_NAME) + figureStep(ink) +
    ink.descent(Type.AREA_VALUE)

/**
 * From this visible height an area shows its name and size in the display face: its two lines
 * with the large figure, and the room over and under them.
 */
fun tallFrom(ink: Ink) = tallWords(ink) + 2 * PAD

/** The least height of a row that holds a small name over its size. */
fun lowRow(ink: Ink) = maxOf(LOW_ROW, smallWords(ink) + 2 * PAD + MAP_GAP)

/** A baseline as the drawing has it: the text centred in a line of [line] sp from [top]. */
private fun Ink.baseline(top: Float, line: Float, type: Type) =
    top + (sp(line) - ascent(type) - descent(type)) / 2 + ascent(type)

/** x of the line through (x0, y0) and (x1, y1) at [y]. */
private fun along(x0: Float, y0: Float, x1: Float, y1: Float, y: Float) =
    if (y1 == y0) x0 else x0 + (x1 - x0) * (y - y0) / (y1 - y0)

/** How high a small area's two lines are, which grows with the text. */
fun smallWords(ink: Ink) = ink.ascent(Type.AREA_NAME) + ink.descent(Type.AREA_NAME) + LINES +
    ink.ascent(Type.AREA_VALUE) + ink.descent(Type.AREA_VALUE)

/**
 * How wide each area has to be for its name and size, one over the other, clear of the cuts at
 * both sides.
 */
fun nameWidths(names: Array<String>, values: Array<String>, ink: Ink): NameWidths {
    fun set(named: Type, sized: Type, block: Float, broken: Boolean = false) = FloatArray(names.size) {
        val value = values[it]
        val figure = if (sized == Type.AREA_FIGURE || sized == Type.AREA_MID_FIGURE) {
            val at = unitAt(value)
            ink.width(value.substring(0, at), sized) + ink.width(value.substring(at), sized.unit)
        } else ink.width(value, sized)
        // The cuts lean, so two lines of text have less than the area's middle width.
        val parts = if (broken) halves(names[it]) else null
        val name = if (parts == null) ink.width(names[it], named)
            else maxOf(ink.width(parts.first, named), ink.width(parts.second, named))
        maxOf(name, figure) + 2 * (CLEAR + MAP_GAP / 2) +
            block * Style.TAN + SPARE
    }
    val words = smallWords(ink)
    val high = tallWords(ink)
    val small = set(Type.AREA_SMALLER, Type.AREA_SMALLER_VALUE, words)
    return NameWidths(
        listOf(set(Type.AREA_TALL_NAME, Type.AREA_FIGURE, high),
            set(Type.AREA_MID_NAME, Type.AREA_MID_FIGURE, high), small),
        listOf(set(Type.AREA_NAME, Type.AREA_VALUE, words),
            set(Type.AREA_NAME, Type.AREA_VALUE, words), small,
            // Where even that is too much, as with all six in one low row, the names alone.
            FloatArray(names.size) {
                ink.width(names[it], Type.AREA_SMALLER) + 2 * (CLEAR + MAP_GAP / 2) +
                    words * Style.TAN + SPARE
            }),
        tallFrom(ink) + MAP_GAP, lowRow(ink), maxOf(LOW_ROW, words + MAP_GAP + 1),
        listOf(set(Type.AREA_TALL_NAME, Type.AREA_FIGURE, high + lineStep(ink), true),
            set(Type.AREA_MID_NAME, Type.AREA_MID_FIGURE, high + lineStep(ink), true), small),
        tallFrom(ink) + lineStep(ink) + MAP_GAP)
}

/** From one line of a broken name to the next. */
private fun lineStep(ink: Ink) = ink.sp(Type.AREA_TALL_NAME.sp * 1.2f)

/** A name of several words as two lines, the last word on the second. */
private fun halves(name: String): Pair<String, String>? {
    val at = name.lastIndexOf(' ')
    return if (at > 0) name.substring(0, at) to name.substring(at + 1) else null
}

/** Where a size's unit starts, after its figure and the space. */
private fun unitAt(value: String): Int {
    val digits = value.indexOfLast(Char::isDigit) + 1
    return if (value.getOrNull(digits)?.isWhitespace() == true) digits + 1 else digits
}

/** How an area's words are set, the largest first: its name and its size switch together. */
private val HIGH = listOf(
    Type.AREA_TALL_NAME to Type.AREA_FIGURE,
    Type.AREA_MID_NAME to Type.AREA_MID_FIGURE,
    Type.AREA_SMALLER to Type.AREA_SMALLER_VALUE)
private val LOW = listOf(
    Type.AREA_NAME to Type.AREA_VALUE,
    Type.AREA_SMALLER to Type.AREA_SMALLER_VALUE)

/**
 * Every area's words. A row is set in one style, the largest that each of its areas can take,
 * so that neighbours match. A thin row has name and size on one line, if all of it can.
 */
fun allMapWords(
    cells: Array<FloatArray>, width: Float, height: Float, names: Array<String>,
    values: Array<String>, ink: Ink,
): List<List<Word>> {
    fun words(i: Int, from: Int) =
        mapWords(cells[i], width, height, names[i], values[i], ink, from)
    val own = cells.indices.map { i ->
        val name = words(i, 0).firstOrNull()?.type
        maxOf(0, HIGH.indexOfFirst { it.first == name }, LOW.indexOfFirst { it.first == name })
    }
    val rows = cells.indices.groupBy { cells[it][1] }.values
    val out = MutableList(cells.size) { emptyList<Word>() }
    for (row in rows) {
        var lines: List<List<Word>>? = null
        for (style in LOW.indices) {
            val all = row.mapNotNull { i ->
                AreaWords(cells[i], width, height, names[i], values[i], ink, style).line()
            }
            if (all.size == row.size) {
                lines = all
                break
            }
        }
        val from = row.maxOf { own[it] }
        row.forEachIndexed { at, i -> out[i] = lines?.get(at) ?: words(i, from) }
    }
    return out
}

/**
 * One area's words. [p] is its outline in a map [width] by [height]; [from] is the first style
 * that may be used.
 */
fun mapWords(
    p: FloatArray, width: Float, height: Float, name: String, value: String, ink: Ink,
    from: Int = 0,
): List<Word> = AreaWords(p, width, height, name, value, ink, from).words()

private class AreaWords(
    private val p: FloatArray, private val width: Float, private val height: Float,
    private val name: String, private val value: String, private val ink: Ink,
    private val from: Int,
) {
    // What shows of the area, inside the gaps.
    private val top = if (p[1] > 0) p[1] + MAP_GAP / 2 else 0f
    private val foot = if (p[5] < height) p[5] - MAP_GAP / 2 else height
    private val out = ArrayList<Word>(2)

    fun words(): List<Word> {
        if (foot - top >= tallFrom(ink)) tall()
        else if (foot - top < smallWords(ink)) oneLine()
        else twoLines()
        return out
    }

    /**
     * Name and size on one line, in the middle of a thin area, in the style [from]. Null if the
     * area is tall, or hasn't the height or width for it.
     */
    fun line(): List<Word>? {
        val (named, sized) = LOW[from]
        val up = maxOf(ink.ascent(named), ink.ascent(sized))
        val high = up + maxOf(ink.descent(named), ink.descent(sized))
        if (foot - top >= tallFrom(ink) || foot - top < high) return null
        val start = top + (foot - top - high) / 2
        val first = Word(name, left(AFTER_SMALL, start), start + up, named)
        val second = Word(value, first.x + ink.width(name, named) + AFTER_NAME, start + up, sized)
        return if (fits(first) && fits(second)) listOf(first, second) else null
    }

    /** Up to the right cut, which is furthest in at the line's foot. */
    private fun room(baseline: Float, x: Float) =
        (if (p[2] >= width && p[4] >= width) width - CLEAR
        else along(p[2], p[3], p[4], p[5], baseline) - MAP_GAP / 2 - CLEAR) - x

    private fun fits(word: Word) = ink.width(word.text, word.type) +
        (if (word.unit.isEmpty()) 0f else ink.width(word.unit, word.type.unit)) <=
        room(word.baseline, word.x)

    /**
     * The first of [styles] that takes all its words, the name being all of each but the last;
     * or else a name alone, and failing that nothing. Never the size alone, and nothing cut
     * short.
     */
    private fun add(styles: List<List<Word>>, from: Int = this.from) {
        val left = styles.drop(minOf(from, styles.lastIndex))
        val all = left.firstOrNull { words ->
            words.last().baseline <= foot && words.all(::fits)
        }
        if (all != null) out.addAll(all)
        else left.map { it.first() }.firstOrNull(::fits)?.let(out::add)
    }

    private fun left(after: Float, textTop: Float) =
        if (p[0] <= 0 && p[6] <= 0) EDGE
        else maxOf((p[0] + p[6]) / 2 + after,
            along(p[0], p[1], p[6], p[7], textTop) + MAP_GAP / 2 + CLEAR)

    private fun tall() {
        val space = unitAt(value)
        val styles = ArrayList<List<Word>>()
        var before = 0
        HIGH.forEachIndexed { at, (named, sized) ->
            if (at == from) before = styles.size
            val plain = named == Type.AREA_SMALLER
            // The size's baseline is as high over the foot in every style and every row, low
            // ones too: figures have nothing below it.
            val figure = foot - PAD - ink.descent(Type.AREA_VALUE)
            val title = if (named == Type.AREA_TALL_NAME) figure - figureStep(ink)
                else figure - ink.ascent(sized) - LINES - ink.descent(named)
            val x = left(AFTER_TALL, title - ink.ascent(named))
            val size = if (plain) Word(value, x, figure, sized)
                else Word(value.substring(0, space), x, figure, sized,
                    unit = value.substring(space))
            styles.add(listOf(Word(name, x, title, named), size))
            // In the same style over two lines, before a smaller one.
            val parts = halves(name)
            val upper = title - lineStep(ink)
            if (!plain && parts != null && upper - ink.ascent(named) >= top + PAD) {
                val start = left(AFTER_TALL, upper - ink.ascent(named))
                styles.add(listOf(Word(parts.first, start, upper, named),
                    Word(parts.second, start, title, named), size.copy(x = start)))
            }
        }
        add(styles, before)
    }

    private fun oneLine() {
        // Room for one line: the name's.
        add(LOW.map { (named, _) ->
            val start = top +
                maxOf(0f, (foot - top - ink.ascent(named) - ink.descent(named)) / 2)
            val word = Word(name, left(AFTER_SMALL, start), start + ink.ascent(named), named)
            // There is no line for a size.
            listOf(word, word.copy(baseline = foot + height))
        })
    }

    private fun twoLines() {
        add(LOW.map { (named, sized) ->
            val start = top + maxOf(0f, (foot - top - ink.ascent(named) - ink.descent(named) -
                LINES - ink.ascent(sized) - ink.descent(sized)) / 2)
            val title = start + ink.ascent(named)
            val x = left(AFTER_SMALL, start)
            listOf(Word(name, x, title, named), Word(value, x,
                title + ink.descent(named) + LINES + ink.ascent(sized), sized))
        })
    }
}

/** The free bar's height, and the room at its ends. */
private const val BAR = 52f
private const val BAR_PAD = 22f
const val BAR_STROKE = 2f
/** The bar's slanted ends stand this much further in than its stroke needs. */
private const val SLANT_ROOM = 1.5f
/** What the bar keeps over and under its figure together, and the figure's line, sp. */
private const val BAR_ROOM = 8
private const val FIGURE_LINE = 32f
/** A line of the total beside the figure, sp. */
private const val TOTAL_LINE = 16f

fun barHeight(ink: Ink): Float = maxOf(BAR,
    ink.ascent(Type.FREE_FIGURE) + ink.descent(Type.FREE_FIGURE) + BAR_ROOM,
    ink.sp(FIGURE_LINE) + BAR_ROOM)

/** The bar's outline, held in by half its stroke: it leans as the map's cuts do. */
fun barOutline(width: Float, height: Float, out: FloatArray) {
    val dx = height * Style.TAN
    val half = BAR_STROKE / 2
    floatArrayOf(
        dx + SLANT_ROOM, half, width - half, half,
        width - dx - SLANT_ROOM, height - half, half, height - half,
    ).copyInto(out)
}

/** The free figure at the left of the bar, the total at its right end. */
fun barWords(
    width: Float, height: Float, free: String, total: String, almost: String, ink: Ink,
): List<Word> {
    val lines = if (almost.isEmpty()) 1 else 2
    var top = (height - ink.sp(TOTAL_LINE) * lines) / 2
    val right = width - BAR_PAD
    val out = arrayListOf(
        Word(free, BAR_PAD,
            (height - ink.ascent(Type.FREE_FIGURE) - ink.descent(Type.FREE_FIGURE)) / 2 +
                ink.ascent(Type.FREE_FIGURE), Type.FREE_FIGURE),
        Word(total, right, ink.baseline(top, TOTAL_LINE, Type.FREE_TOTAL), Type.FREE_TOTAL, atEnd = true))
    if (almost.isNotEmpty()) {
        top += ink.sp(TOTAL_LINE)
        out.add(Word(almost, right, ink.baseline(top, TOTAL_LINE, Type.FREE_ALMOST), Type.FREE_ALMOST,
            atEnd = true))
    }
    return out
}

/** The thin strip of the map's colours, where the map itself is folded away. */
const val STRIP = 14f
private const val STRIP_GAP = 2f
// The folded bar: its sides and top, the figure's line, between words, the lines after it and
// their line, over the strip and under it.
private const val FOLD_SIDE = 16f
private const val FOLD_TOP = 8f
private const val FOLD_FIGURE_LINE = 34f
private const val FOLD_BETWEEN = 10
private const val FOLD_LINE = 18f
private const val OVER_STRIP = 6
private const val UNDER_STRIP = 4
/** No type is narrower than this share of all of them, so that each can be seen. */
private const val LEAST_SHARE = 0.025

class Folded(val words: List<Word>, val stripTop: Float, val height: Float)

/**
 * The same as text, for where the map is folded away: the figure and the total on one line, or
 * on two where one is too narrow, and the strip under them.
 */
fun foldedWords(width: Float, free: String, total: String, almost: String, ink: Ink): Folded {
    val pad = FOLD_SIDE
    val figure = ink.baseline(FOLD_TOP, FOLD_FIGURE_LINE, Type.FREE_FIGURE)
    val out = arrayListOf(Word(free, pad, figure, Type.FREE_FIGURE))
    var x = pad + ink.width(free, Type.FREE_FIGURE) + FOLD_BETWEEN
    var baseline = figure
    var foot = FOLD_TOP + ink.sp(FOLD_FIGURE_LINE)
    fun place(text: String, type: Type) {
        if (x > pad && x + ink.width(text, type) > width - pad) {
            x = pad
            baseline = ink.baseline(foot, FOLD_LINE, type)
            foot += ink.sp(FOLD_LINE)
        }
        out.add(Word(text, x, baseline, type))
        x += ink.width(text, type) + FOLD_BETWEEN
    }
    place(total, Type.FREE_TOTAL)
    if (almost.isNotEmpty()) place(almost, Type.FREE_ALMOST)
    val strip = foot + OVER_STRIP
    return Folded(out, strip, strip + STRIP + UNDER_STRIP)
}

/**
 * The outlines of the strip [width] wide from [top]: the types that take any space, largest
 * first. Returns each one's type and outline.
 */
fun stripOutlines(bytes: LongArray, width: Float, top: Float): List<Pair<Int, FloatArray>> {
    val used = bytes.indices.filter { bytes[it] > 0 }.sortedByDescending { bytes[it] }
    if (used.isEmpty()) return emptyList()
    val least = bytes.sum() * LEAST_SHARE
    val total = used.sumOf { maxOf(bytes[it].toDouble(), least) }
    val room = width - STRIP_GAP * (used.size - 1)
    val dx = STRIP * Style.TAN
    var x = 0f
    return used.mapIndexed { at, type ->
        val end = if (at == used.lastIndex) width
            else x + (room * maxOf(bytes[type].toDouble(), least) / total).toFloat()
        val outline = floatArrayOf(
            if (at == 0) x else x + dx, top, if (at == used.lastIndex) end else end + dx, top,
            end, top + STRIP, x, top + STRIP)
        x = end + STRIP_GAP
        type to outline
    }
}
