package app.blitzfiles.search

/** JNI surface of the second look: typos, and where downloads came from. */
object NativeSearch {
    init {
        System.loadLibrary("blitz")
    }

    /**
     * What [NativeCore.indexSearchFiltered] with the same arguments leaves out: first the files
     * that match once where they came from counts, `split[0]` of them, then similar names, which
     * are looked for only if fewer than [screenful] match without them. [exact] is how many the
     * exact search found. A packed list of full paths.
     */
    external fun similar(
        query: ByteArray, limit: Int, ticket: Int, types: Int, sources: ByteArray,
        bounds: LongArray, exact: Int, screenful: Int, split: IntArray,
    ): ByteArray

    /** Drops the sizes and times read while searching. */
    external fun forgetFiles()

    /** Extra words for the files in [paths], a packed list: [words] is one in the same order. */
    external fun setExtras(paths: ByteArray, words: ByteArray)

    /** The letters of [name] that [query] matched, typos and all, as (start, end) pairs. */
    external fun ranges(name: ByteArray, query: ByteArray): IntArray

    /** Which line of [told] accounts for a word of [query] that [name] lacks, or -1. */
    external fun explains(name: ByteArray, told: ByteArray, query: ByteArray): Int
}
