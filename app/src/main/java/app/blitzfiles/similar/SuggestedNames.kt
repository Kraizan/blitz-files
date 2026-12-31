package app.blitzfiles.similar

import app.blitzfiles.core.NAME_BYTES

/** What FAT, exFAT or Android keeps out of a name, which a title is free to have. */
private const val FORBIDDEN = "/\\:*?\"<>|"

/** Words a collection's name can do without at its ends, such as "of" in "Statement of". */
private const val LEAST_WORD = 2

private fun cleaned(title: String) = title
    .map { if (it in FORBIDDEN || it.isISOControl()) ' ' else it }.joinToString("")
    .replace(Regex("\\s+"), " ")
    // A leading dot would hide the file, and a drive keeps no trailing one.
    .trim { it == ' ' || it == '.' }

/**
 * The name [title] would give a file now called [current], with the same extension, or null if
 * nothing usable is left or it is the name it has.
 */
fun suggestedName(title: String, current: String): String? {
    val dot = current.lastIndexOf('.')
    val extension = if (dot > 0) current.substring(dot) else ""
    var stem = cleaned(title)
    while (stem.isNotEmpty() && (stem + extension).toByteArray().size > NAME_BYTES) {
        // Never half of a letter made of two chars.
        val drop = if (stem.last().isLowSurrogate()) 2 else 1
        stem = stem.dropLast(drop).trimEnd(' ', '.')
    }
    return (stem + extension).takeIf { stem.isNotEmpty() && it != current }
}

/** As apps name what they save, such as `DOC-20260101-WA0003`: no word of it is the user's. */
private val APP_PATTERN = Regex("\\p{L}{1,4}[-_]\\d{6,}[-_]\\p{L}{0,3}\\d{2,}")

private fun words(name: String) = name.substringBeforeLast('.').replace(APP_PATTERN, " ")
    // Marks such as a vowel sign belong to their word.
    .split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
    .filter { word -> word.length >= LEAST_WORD && word.none(Char::isDigit) }

/**
 * A name for a collection of documents: the title they all share, else the words all their
 * names have, as the first has them, else empty. [titles] has one for each, empty where none.
 */
fun collectionName(names: List<String>, titles: List<String>): String {
    val title = titles.firstOrNull().orEmpty()
    if (title.isNotEmpty() && titles.all { it.equals(title, ignoreCase = true) }) {
        return cleaned(title)
    }
    val first = names.firstOrNull()?.let(::words) ?: return ""
    var shared = first.map { it.lowercase() }.toSet()
    for (name in names.drop(1)) shared = shared intersect words(name).map { it.lowercase() }.toSet()
    return first.filter { it.lowercase() in shared }.distinctBy { it.lowercase() }.joinToString(" ")
}
