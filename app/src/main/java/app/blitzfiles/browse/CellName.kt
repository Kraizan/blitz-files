package app.blitzfiles.browse


private const val ELLIPSIS = "\u2026"

/**
 * A grid cell's name on two lines: [text] is what is shown. Lines break between words or after
 * _ - . ; and where that would leave the first line nearly empty inside a name made of such
 * parts, the line is filled instead. A plain word is never broken. What is still too long loses
 * its middle, so that its end and extension stay.
 * Plain text arithmetic, so that it can be tested.
 */
class CellName(private val name: String, val text: String) {
    /** Where each run of shown letters starts, in [text] and in the name, and its length. */
    private val runs = ArrayList<IntArray>(3)

    init {
        var end = text.length
        var limit = name.length
        // From the end, which a shortened name keeps; the first run is the name's own start.
        while (end > 0) {
            var start = end
            while (start > 0 && text[start - 1] != '\n' && text[start - 1] != ELLIPSIS[0]) start--
            val length = end - start
            if (length > 0) {
                val at = if (start == 0) 0
                    else name.lastIndexOf(text.substring(start, end), limit - length)
                runs.add(0, intArrayOf(start, maxOf(0, at), length))
                limit = maxOf(0, at)
            }
            end = start - 1
        }
    }

    /** Where the name's letter [at] is in [text]; a hidden one is at the ellipsis. */
    fun shown(at: Int): Int {
        var after = 0
        for ((inText, inName, length) in runs) {
            if (at < inName) break
            if (at < inName + length) return inText + at - inName
            after = inText + length
        }
        val dots = text.indexOf(ELLIPSIS[0], after)
        return if (dots >= 0) dots else minOf(after, text.length - 1)
    }

    companion object {
        /**
         * [fits] says whether a string goes on one line; [boundary] whether the name may be
         * split at an index, which it may not be inside a letter and its marks.
         */
        fun of(
            name: String, fits: (String) -> Boolean, boundary: (Int) -> Boolean,
            /** Whether a string takes enough of a line to be left as the first one. */
            enough: (String) -> Boolean = { true },
        ): CellName {
            if (fits(name)) return CellName(name, name)
            fun breaks(i: Int) = (name[i - 1] in "_-.; " || name[i] == ' ') && boundary(i)
            var cut = name.length - 1
            while (cut > 0 && !(breaks(cut) && fits(name.substring(0, cut).trimEnd()))) cut--
            if (cut == 0 || name[cut - 1] != ' ' && name[cut] != ' ' &&
                !enough(name.substring(0, cut))) {
                var full = name.length - 1
                while (full > cut && !(boundary(full) && fits(name.substring(0, full)))) full--
                if (full > cut && madeOfParts(name, full)) cut = full
            }
            val first = if (cut > 0) name.substring(0, cut).trimEnd() else {
                // The first word alone is too long. With words after it, it is shortened and
                // they follow; otherwise the whole name is one line without its middle.
                cut = name.indexOf(' ')
                if (cut <= 0) return CellName(name, middle(name, fits, boundary))
                middle(name.substring(0, cut), fits, boundary)
            }
            var from = cut
            while (from < name.length - 1 && name[from] == ' ') from++
            var second = name.substring(from)
            while (!fits(second) && from < name.length - 1) {
                from++
                if (boundary(from)) second = ELLIPSIS + name.substring(from)
            }
            return CellName(name, first + "\n" + second)
        }

        /** Whether the word at [at], up to any extension, has digits or separators in it. */
        private fun madeOfParts(name: String, at: Int): Boolean {
            val start = name.lastIndexOf(' ', at - 1) + 1
            var end = name.indexOf(' ', at).let { if (it < 0) name.length else it }
            val dot = name.lastIndexOf('.', end - 1)
            if (end == name.length && dot > start) end = dot
            return (start until end).any { name[it] in "_-.;" || name[it].isDigit() }
        }

        /** [word] with as much of both its ends as fits on a line. */
        private fun middle(
            word: String, fits: (String) -> Boolean, boundary: (Int) -> Boolean,
        ): String {
            fun keeping(letters: Int): String {
                var head = letters / 2
                var tail = letters - head
                while (head > 0 && !boundary(head)) head--
                while (tail > 0 && !boundary(word.length - tail)) tail--
                return word.substring(0, head) + ELLIPSIS + word.substring(word.length - tail)
            }
            var low = 1
            var high = word.length - 1
            while (low < high) {
                val half = (low + high + 1) / 2
                if (fits(keeping(half))) low = half else high = half - 1
            }
            return keeping(low)
        }
    }
}
