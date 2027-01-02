package app.blitzfiles

/** JNI surface of the native core. The packed list format is described in DESIGN.md. */
object NativeCore {
    /** What a refresh returns when storage holds what is indexed, and nothing was written. */
    const val UNCHANGED = Int.MIN_VALUE

    const val FLAG_SHOW_HIDDEN = 1

    init {
        System.loadLibrary("blitz")
    }

    /** Sorted packed listing of [path], or a packed list whose count is -errno. */
    external fun listDir(path: ByteArray, flags: Int): ByteArray

    /**
     * Fills [out] with (size, mtime seconds) pairs for [count] entries of [listing]
     * starting at [from]. Failed entries get -1. Returns the number of entries written.
     */
    external fun statEntries(dir: ByteArray, listing: ByteArray, from: Int, count: Int, out: LongArray): Int

    /** A read-only descriptor of the ordinary file at [path], to be closed, or -errno. */
    external fun openRead(path: ByteArray): Int

    /** Maps the cached index for [root]. Returns its entry count, or 0 if there was no usable cache. */
    external fun indexOpen(cacheFile: ByteArray, root: ByteArray): Int

    /** Brings the index up to date and saves it. Blocking. Returns the entry count or -errno. */
    external fun indexRefresh(): Int

    /** Packed list of full paths matching [query]. Empty if [ticket] was cancelled. */
    external fun indexSearch(query: ByteArray, limit: Int, ticket: Int): ByteArray

    /**
     * [indexSearch] among entries of the TYPE_ kinds in [types] (0 for all), inside the folders in
     * [sources] (paths, each ended by a zero byte; empty for everywhere) and, with [bounds],
     * whose time and size are within (since, until, least, most), read from storage. [order] is
     * a ResultOrder's ordinal. An empty query lists what passes, newest first; [hidden] keeps
     * hidden files in that.
     */
    external fun indexSearchFiltered(
        query: ByteArray, limit: Int, ticket: Int, types: Int, sources: ByteArray,
        bounds: LongArray, order: Int, hidden: Boolean,
    ): ByteArray

    /**
     * [listing], of names or full paths, sorted [by] a SORT_ constant, with [flags] of the
     * SORT_ flags. [stats] holds (size, mtime) pairs for date and size, or is empty, and is put
     * in the new order.
     */
    external fun sortListing(
        listing: ByteArray, by: Int, descending: Boolean, flags: Int, stats: LongArray,
    ): ByteArray

    /**
     * The bytes each folder of [listing] holds, into [out], one for each entry: -1 for what isn't
     * a folder or was cut short by [folderSizesCancel]. Blocking.
     */
    external fun folderSizes(
        dir: ByteArray, listing: ByteArray, hidden: Boolean, job: Int, out: LongArray,
    ): Int

    /** Stops every [folderSizes] whose job is less than or equal to [job]. */
    external fun folderSizesCancel(job: Int)

    /**
     * How many [indexSearchFiltered] would give with no limit and no bounds. -1 if [ticket] was
     * cancelled.
     */
    external fun indexCount(
        query: ByteArray, ticket: Int, types: Int, sources: ByteArray, hidden: Boolean,
    ): Int

    /** Cancels every search whose ticket is less than or equal to [ticket]. */
    external fun indexCancel(ticket: Int)

    /** Packed list from the index for [path], or a packed error if not in index. */
    external fun indexList(path: ByteArray, flags: Int): ByteArray

    /** How many entries [indexList] would give for [path], or less than 0 if not in index. */
    external fun indexCountIn(path: ByteArray, flags: Int): Int
}
