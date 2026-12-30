package app.blitzfiles.preview

/**
 * MediaStore's id for a path, in three arrays sorted by the path's hash, with no object per file.
 * A second hash of another kind guards against two paths that share the first.
 */
class MediaIds private constructor(
    private val hashes: LongArray, private val checks: IntArray, private val ids: LongArray,
) {
    /** The id of the file at [path], or -1. */
    fun find(path: String): Long {
        val hash = hash(path.length, path::get)
        var at = firstOf(hashes, hash)
        if (at >= hashes.size || hashes[at] != hash) return -1
        val check = check(path.length, path::get)
        while (at < hashes.size && hashes[at] == hash) {
            if (checks[at] == check) return ids[at]
            at++
        }
        return -1
    }

    class Builder {
        private var hashes = LongArray(1024)
        private var checks = IntArray(1024)
        private var ids = LongArray(1024)
        private var count = 0

        fun add(path: CharArray, length: Int, id: Long) =
            add(hash(length, path::get), check(length, path::get), id)

        fun add(path: String, id: Long) =
            add(hash(path.length, path::get), check(path.length, path::get), id)

        private fun add(hash: Long, check: Int, id: Long) {
            if (count == hashes.size) {
                hashes = hashes.copyOf(count * 2)
                checks = checks.copyOf(count * 2)
                ids = ids.copyOf(count * 2)
            }
            hashes[count] = hash
            checks[count] = check
            ids[count++] = id
        }

        fun build(): MediaIds {
            val sorted = hashes.copyOf(count).apply { sort() }
            val checked = IntArray(count)
            val found = LongArray(count) { -1 }
            for (i in 0 until count) {
                var at = firstOf(sorted, hashes[i])
                while (found[at] >= 0) at++
                checked[at] = checks[i]
                found[at] = ids[i]
            }
            return MediaIds(sorted, checked, found)
        }
    }

    private companion object {
        /** Where [hash] is first, or would be. */
        fun firstOf(hashes: LongArray, hash: Long): Int {
            var low = 0
            var high = hashes.size
            while (low < high) {
                val middle = (low + high) ushr 1
                if (hashes[middle] < hash) low = middle + 1 else high = middle
            }
            return low
        }

        /** FNV-1a. */
        inline fun hash(length: Int, at: (Int) -> Char): Long {
            var hash = -0x340d631b7bdddcdbL
            for (i in 0 until length) hash = (hash xor at(i).code.toLong()) * 0x100000001b3L
            return hash
        }

        inline fun check(length: Int, at: (Int) -> Char): Int {
            var check = length
            for (i in 0 until length) check = check * 31 + at(i).code
            return check
        }
    }
}
