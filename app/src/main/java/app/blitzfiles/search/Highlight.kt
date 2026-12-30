package app.blitzfiles.search


/**
 * Where a search matched, as positions in the original name. Mirrors the engine: words are split
 * on ASCII white space and '/', and compared after lowercasing each code point.
 */
object Highlight {
    val NONE = IntArray(0)
    private const val MAX_WORDS = 16
    private const val DOTTED_CAPITAL_I = 0x130

    fun words(query: String): List<String> =
        query.split(' ', '\t', '\n', '\u000c', '\r', '/')
            .filter { it.isNotEmpty() }.take(MAX_WORDS).map { fold(it, null, null) }

    /** Lowercases [text]. [starts] and [ends] get, for each result char, its source in [text]. */
    private fun fold(text: String, starts: IntArray?, ends: IntArray?): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val point = text.codePointAt(i)
            val next = i + Character.charCount(point)
            val from = out.length
            // The one lowercase mapping that adds a code point, which the engine applies too.
            if (point == DOTTED_CAPITAL_I) out.append("i\u0307")
            else out.appendCodePoint(Character.toLowerCase(point))
            if (starts != null && ends != null) {
                for (j in from until out.length) {
                    starts[j] = i
                    ends[j] = next
                }
            }
            i = next
        }
        return out.toString()
    }

    private fun inWord(c: Char) = c.isLetterOrDigit() || Character.getType(c).let {
        it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt()
    }

    /** [ranges], each widened to the whole of the words it touches: for a similar name. */
    fun wholeWords(name: String, ranges: IntArray): IntArray {
        val out = IntArray(ranges.size)
        var size = 0
        for (i in ranges.indices step 2) {
            var start = ranges[i]
            var end = ranges[i + 1]
            while (start > 0 && inWord(name[start - 1]) && inWord(name[start])) start--
            while (end < name.length && inWord(name[end]) && inWord(name[end - 1])) end++
            if (size > 0 && start <= out[size - 1]) {
                out[size - 1] = maxOf(out[size - 1], end)
            } else {
                out[size++] = start
                out[size++] = end
            }
        }
        return out.copyOf(size)
    }

    /** (start, end) pairs in [name], sorted and not overlapping: one match for each word. */
    fun ranges(name: String, words: List<String>): IntArray {
        if (words.isEmpty()) return NONE
        // Folding at most doubles the length.
        val starts = IntArray(name.length * 2)
        val ends = IntArray(name.length * 2)
        val folded = fold(name, starts, ends)
        val found = ArrayList<Long>(words.size)
        for (word in words) {
            val at = place(folded, word)
            if (at >= 0) {
                found.add((starts[at].toLong() shl 32) or ends[at + word.length - 1].toLong())
            }
        }
        if (found.isEmpty()) return NONE
        found.sort()
        val out = IntArray(found.size * 2)
        var size = 0
        for (pair in found) {
            val start = (pair shr 32).toInt()
            val end = pair.toInt()
            if (size > 0 && start <= out[size - 1]) {
                out[size - 1] = maxOf(out[size - 1], end)
            } else {
                out[size++] = start
                out[size++] = end
            }
        }
        return out.copyOf(size)
    }

    /** The match the engine ranks by: at the start of the name, else of a word, else the first. */
    private fun place(name: String, word: String): Int {
        val first = name.indexOf(word)
        var at = first
        while (at > 0) {
            val before = name[at - 1]
            if (before.code < 128 && !before.isLetterOrDigit()) return at
            at = name.indexOf(word, at + 1)
        }
        return first
    }
}
