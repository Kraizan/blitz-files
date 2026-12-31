package app.blitzfiles.similar

import app.blitzfiles.core.DOT

/** One of the things a row's second line says. Those with the lowest [keep] go first. */
class Part(val text: String, val keep: Int)

/** A line's [parts] as they are joined, without the empty ones. */
fun joined(parts: List<Part>) = parts.filter { it.text.isNotEmpty() }.joinToString(DOT) { it.text }

/**
 * A second line with a document's [title] in front of [parts], after [lead]. The title alone is
 * ever cut: while it would have less than [least] (and less than it needs), a part makes way.
 */
fun titleLine(
    title: String, parts: List<Part>, width: Float, least: Float,
    measure: (String) -> Float, cut: (String, Float) -> String, lead: String = "",
): String {
    val before = if (lead.isEmpty()) "" else lead + DOT
    val kept = parts.filter { it.text.isNotEmpty() }.toMutableList()
    val wanted = measure(title)
    while (true) {
        val rest = if (kept.isEmpty()) "" else DOT + joined(kept)
        val room = width - measure(before) - measure(rest)
        if (wanted <= room) return before + title + rest
        if (room >= least || kept.isEmpty()) return before + cut(title, room) + rest
        kept.remove(kept.minBy { it.keep })
    }
}
