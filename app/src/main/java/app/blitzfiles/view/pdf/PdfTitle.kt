package app.blitzfiles.view.pdf

/*
 * What a PDF calls itself: the biggest text near the top of its first page, told by the shape of
 * the text alone, so that it works in any language. A wrong title is worse than none.
 */

/** Where a piece of the page's text is drawn, in points from its top left corner. */
internal class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val height get() = bottom - top
}

/** A line of the page: its text as it would be said, its place in the text and on the page. */
private class TitleLine(val text: String, val from: Int, val to: Int, val boxes: List<Box>) {
    val height = boxes.maxOf { it.height }
    val left = boxes.minOf { it.left }
    val right = boxes.maxOf { it.right }
    val top = boxes.minOf { it.top }
    val bottom = boxes.maxOf { it.bottom }
}

/** Lines with fewer letters are not measured at all. */
private const val LINE_LETTERS = 4
private const val TITLE_LETTERS = 5
private const val LETTER_SHARE = 0.6f
private const val MOST_DIGITS = 8
private const val MOST_COMMAS = 1
private const val MOST_CHARS = 60
/** Two lines of a title are no longer than this together. */
private const val MOST_JOINED = 55
/** Width for each character, in heights: outside this it is columns, or not one line. */
private const val NARROWEST = 0.3f
private const val WIDEST = 0.8f
/** Heights this near are the same. */
private const val SAME_HEIGHT = 0.1f
/** How much taller than most lines a title is; less will do for a short one high up. */
private const val OVER_BODY = 1.2f
private const val SHORT_OVER_BODY = 1.1f
private const val SHORT_WORDS = 5
private const val HIGH_UP = 0.3f
/** Gaps wider than this many word heights are between columns. */
private const val COLUMN_GAP = 1.5f
/** Words this much shorter than their line mean its height is not that of its letters. */
private const val LEAST_WORD_HEIGHT = 0.6f
/** Words measured to check a title, and titles checked before giving up. */
private const val CHECKED_WORDS = 12
private const val TRIES = 3
/** This many lines beside one make it a row of a table. */
private const val ROW = 2
/** How far under a line its second may begin, in heights. */
private const val LINE_GAP = 0.8f

/** A web address: a scheme, "www.", or a name and an ending in small letters. */
private val WEB = Regex("""://|[Ww]{3}\.|[a-z0-9-]+\.[a-z]{2,6}(?![\p{L}\p{N}])""")
/** A field and its number, such as "Page No .: 1", or set apart from its value: "Currency : INR". */
private val FIELD = Regex("""[:：][^\p{L}]*$|\s[:：]\s""")
private val SPACE = Regex("""[\s\p{Z}]+""")

private fun mark(c: Char) = Character.getType(c).let {
    it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt()
}

/** Ideographs are square and each says as much as a few letters. */
private fun ideograph(c: Char) = Character.isIdeographic(c.code)

private fun letter(c: Char): Int =
    if (ideograph(c)) 2 else if (c.isLetter() || mark(c)) 1 else 0

private fun letters(text: String) = text.sumOf(::letter)

private fun width(c: Char): Int =
    if (ideograph(c)) 2
    else if (Character.getType(c) == Character.NON_SPACING_MARK.toInt()) 0 else 1

/** How many characters wide [text] is, roughly. */
private fun widths(text: String) = text.sumOf(::width)

/** Words drawn twice for a shadow, "Ticket Ticket Information Information", are said once. */
private fun once(text: String): String {
    val words = text.split(' ')
    if (words.size % 2 != 0 || (words.indices step 2).any { words[it] != words[it + 1] }) {
        return text
    }
    return words.filterIndexed { i, _ -> i % 2 == 0 }.joinToString(" ")
}

/** Text that could be of a title, whatever its place or length. */
private fun plain(text: String): Boolean {
    val inked = text.count { it != ' ' }
    return inked > 0 && text.count { it.isLetter() || mark(it) } >= inked * LETTER_SHARE &&
        text.count { it.isDigit() } <= MOST_DIGITS &&
        text.none { it in "~{}<>|=@" } &&
        text.count { it == ',' || it == '，' || it == '،' } <= MOST_COMMAS &&
        text.last() !in ":：,，،" &&
        text != "Image" && !WEB.containsMatchIn(text) && !FIELD.containsMatchIn(text)
}

/** Neither cut at its start nor the middle of a sentence. */
private fun begins(text: String): Boolean {
    val first = text.first()
    return (first.isLetterOrDigit() || first in "\"'“‘«([¿¡「『【《") &&
        text.firstOrNull { it.isLetter() }?.isLowerCase() != true
}

private fun shaped(line: TitleLine) =
    (line.right - line.left) / (widths(line.text) * line.height) in NARROWEST..WIDEST

private fun overlapping(a: Box, b: Box) = a.left < b.right && b.left < a.right

/** One line across the page, not cells side by side or one under another. */
private fun inOneLine(boxes: List<Box>, height: Float): Boolean =
    boxes.sortedBy { it.left }.zipWithNext().all { (a, b) ->
        a.top < b.bottom && b.top < a.bottom && b.left - a.right <= height * COLUMN_GAP
    }

/** Whether [line] stands in a row with others, or its height covers other text. */
private fun amongColumns(line: TitleLine, all: List<TitleLine>): Boolean {
    var beside = 0
    for (other in all) {
        val middle = (other.top + other.bottom) / 2
        if (other === line || other.text == line.text || middle <= line.top ||
            middle >= line.bottom) continue
        if (other.left < line.right && line.left < other.right) return true
        beside++
    }
    return beside >= ROW
}

/**
 * Measures the words of [line] one by one: a heading of a table has gaps between them, or a
 * height that none of them has.
 */
private fun wordsAgree(
    text: String, line: TitleLine, bounds: (Int, Int) -> List<Box>, expired: () -> Boolean,
): Boolean {
    val words = ArrayList<Box>()
    var from = line.from
    var measured = 0
    while (from < line.to && measured < CHECKED_WORDS) {
        if (text[from].isWhitespace()) {
            from++
            continue
        }
        var to = from
        while (to < line.to && !text[to].isWhitespace()) to++
        if (expired()) return false
        val boxes = bounds(from, to)
        from = to
        measured++
        if (boxes.isEmpty()) continue
        // One word in two places one under the other is not on one line.
        if (!inOneLine(boxes, line.height)) return false
        words.add(Box(boxes.minOf { it.left }, boxes.minOf { it.top },
            boxes.maxOf { it.right }, boxes.maxOf { it.bottom }))
    }
    if (words.size < 2) return true
    val height = words.map { it.height }.sorted()[words.size / 2]
    if (height < line.height * LEAST_WORD_HEIGHT) return false
    return words.zipWithNext().all { (a, b) ->
        val apart = maxOf(b.left - a.right, a.left - b.right)
        val between = Math.abs((a.top + a.bottom) - (b.top + b.bottom)) / 2
        apart <= height * COLUMN_GAP && between <= maxOf(a.height, b.height) / 2
    }
}

/** The line that goes on with [first] right under it, or null. */
private fun second(first: TitleLine, all: List<TitleLine>): TitleLine? = all.filter {
    it.text != first.text && it.top >= first.top + first.height / 2 &&
        it.top - first.bottom < first.height * LINE_GAP &&
        Math.abs(it.height - first.height) <= first.height * SAME_HEIGHT &&
        overlapping(Box(it.left, it.top, it.right, it.bottom),
            Box(first.left, first.top, first.right, first.bottom)) &&
        first.text.length + 1 + it.text.length <= MOST_JOINED && plain(it.text) && shaped(it)
}.minByOrNull { it.top }

/**
 * The title in [text], a first page [width] by [height] points, or "". [bounds] gives where the
 * characters from one position to another are drawn. At most [mostLines] lines are measured, and
 * nothing is said once [expired].
 */
internal fun titleOf(
    text: String, width: Float, height: Float, mostLines: Int,
    expired: () -> Boolean = { false }, bounds: (Int, Int) -> List<Box>,
): String {
    val lines = ArrayList<TitleLine>()
    var start = 0
    while (start < text.length && lines.size < mostLines) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        var from = start
        var to = end
        while (from < to && text[from].isWhitespace()) from++
        while (to > from && text[to - 1].isWhitespace()) to--
        start = end + 1
        val said = text.substring(from, to)
        if (letters(said) < LINE_LETTERS) continue
        if (expired()) return ""
        val boxes = bounds(from, to).filter { it.height > 0 }
        if (boxes.isEmpty()) continue
        lines.add(TitleLine(once(said.replace(SPACE, " ")), from, to, boxes))
    }
    if (lines.isEmpty() || width <= 0 || height <= 0) return ""
    val body = lines.map { it.height }.sorted()[lines.size / 2]
    val candidates = lines.filterTo(ArrayList()) {
        it.top < height / 2 && letters(it.text) >= TITLE_LETTERS && plain(it.text) &&
            begins(it.text) && shaped(it)
    }
    repeat(TRIES) {
        val tallest = candidates.maxOfOrNull { it.height } ?: return ""
        val line = candidates.filter { it.height >= tallest * (1 - SAME_HEIGHT) }
            .minByOrNull { it.top }!!
        val short = line.text.split(' ').size <= SHORT_WORDS && line.top < height * HIGH_UP
        if (line.height < body * if (short) SHORT_OVER_BODY else OVER_BODY) return ""
        if (line.text.length > MOST_CHARS) return ""
        if (inOneLine(line.boxes, line.height) && !amongColumns(line, lines) &&
            wordsAgree(text, line, bounds, expired)) {
            val next = second(line, lines)
            return if (next == null) line.text else "${line.text} ${next.text}"
        }
        if (expired()) return ""
        candidates.remove(line)
    }
    return ""
}
