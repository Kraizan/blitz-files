package app.blitzfiles.search

import app.blitzfiles.core.Line
import java.text.Normalizer

/** How much of a line is kept before the word, and after it. */
private const val BEFORE = 20
private const val AFTER = 60

/**
 * [c] lowercased and, in Latin letters, without its accent: as the engine folds it, but always
 * one char for one char, so that places in the folded text are places in the text.
 */
private fun fold(c: Char): Char {
    val low = c.lowercaseChar()
    if (low.code < 0xC0) return low
    val base = Normalizer.normalize(low.toString(), Normalizer.Form.NFD)[0]
    return if (base in 'a'..'z') base else low
}

private fun inWord(c: Char) = c.isLetterOrDigit() || Character.getType(c).let {
    it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt()
}

private fun ends(c: Char) = c == '\n' || c == '\r'

/** The part of the line of [text] where a word starts with [term], or null. */
fun excerpt(text: String, term: String, page: Int): Line? {
    if (term.isEmpty()) return null
    val folded = String(CharArray(text.length) { fold(text[it]) })
    val wanted = String(CharArray(term.length) { fold(term[it]) })
    var at = folded.indexOf(wanted)
    while (at > 0 && inWord(folded[at - 1])) at = folded.indexOf(wanted, at + 1)
    if (at < 0) return null
    var from = at
    while (from > 0 && !ends(text[from - 1]) && at - from < BEFORE) from--
    var cutBefore = from > 0 && !ends(text[from - 1])
    // Not from the middle of a word.
    if (cutBefore) {
        val space = text.indexOf(' ', from)
        if (space in from until at) from = space + 1
    }
    var to = at + wanted.length
    while (to < text.length && !ends(text[to]) && to - at < AFTER) to++
    while (from < at && text[from].isWhitespace()) from++
    cutBefore = cutBefore && from > 0
    val start = if (cutBefore) "\u2026" else ""
    val line = start + text.substring(from, to).replace('\t', ' ').trimEnd()
    val word = at - from + start.length
    return Line(page, line, word, word + wanted.length)
}
