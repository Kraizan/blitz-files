package app.blitzfiles.external

import java.io.File

private const val MOST_NUMBERED = 999

/** The most bytes a name may take, less room for " (999)". */
private const val NAME_BYTES = 255 - 8
/** An ending longer than this is part of the name. */
private const val ENDING_MOST = 16
/** What shared storage and FAT drives don't take in a name. */
private const val FORBIDDEN = "\"*:<>?|"

private fun dropped(point: Int): Boolean {
    // Controls, and the marks that reorder text, which can make "exe.jpg" of "gpj.exe".
    return Character.isISOControl(point) || point in 0x200E..0x200F || point in 0x202A..0x202E ||
        point in 0x2066..0x2069 || point == 0xFEFF
}

/**
 * A file name made of what another app calls a file: no path, no control characters, nothing
 * storage refuses, not hidden, not too long, and with [extension] if it has none. [fallback] is
 * used if nothing is left.
 */
fun cleanName(raw: String?, extension: String?, fallback: String): String {
    val last = raw.orEmpty().trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
    val kept = StringBuilder(last.length)
    var i = 0
    while (i < last.length) {
        val point = last.codePointAt(i)
        i += Character.charCount(point)
        when {
            dropped(point) -> {}
            // Half a pair on its own is not text.
            point in 0xD800..0xDFFF -> kept.append('_')
            point < 0x80 && point.toChar() in FORBIDDEN -> kept.append('_')
            else -> kept.appendCodePoint(point)
        }
    }
    var name = kept.toString().trim().trimStart('.', ' ').trimEnd('.', ' ')
    if (name.isEmpty()) name = fallback
    val ending = extension?.lowercase()?.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
    if (ending != null && split(name).second.isEmpty()) name = "$name.$ending"
    return shorten(name, NAME_BYTES)
}

/** A name's stem, and its ending with the dot, or "". */
private fun split(name: String): Pair<String, String> {
    val dot = name.lastIndexOf('.')
    val ending = if (dot > 0) name.substring(dot) else ""
    return if (ending.length in 2..ENDING_MOST && ' ' !in ending) name.substring(0, dot) to ending
    else name to ""
}

private fun shorten(name: String, bytes: Int): String {
    if (name.toByteArray().size <= bytes) return name
    val (stem, ending) = split(name)
    var room = bytes - ending.toByteArray().size
    var end = 0
    while (end < stem.length) {
        val point = stem.codePointAt(end)
        room -= String(Character.toChars(point)).toByteArray().size
        if (room < 0) break
        end += Character.charCount(point)
    }
    return stem.substring(0, end).trimEnd('.', ' ') + ending
}

/** [name] itself the first time, then "name (2).ext" and so on. */
fun numbered(name: String, number: Int): String {
    if (number <= 1) return name
    val (stem, ending) = split(name)
    return "$stem ($number)$ending"
}

/**
 * Gives [part] the first form of [name] that is free in [folder], replacing nothing: the name is
 * taken, by making an empty file, before the rename.
 */
fun place(part: File, folder: File, name: String): File {
    for (number in 1..MOST_NUMBERED) {
        val file = File(folder, numbered(name, number))
        if (!file.createNewFile()) continue
        if (part.renameTo(file)) return file
        file.delete()
        break
    }
    throw CopyFailed(Failure.CANNOT_WRITE)
}
