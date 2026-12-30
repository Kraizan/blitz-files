package app.blitzfiles

/** JNI surface of the native core. The packed list format is described in DESIGN.md. */
object NativeCore {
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
     * [sources] (paths, each ended by a zero byte; empty for everywhere), and, unless [dates] is
     * negative, among the files given to [indexDates] under that key. An empty query then lists
     * the newest.
     */
    external fun indexSearchFiltered(
        query: ByteArray, limit: Int, ticket: Int, types: Int, sources: ByteArray, dates: Long,
    ): ByteArray

    /** Keeps a packed list of full paths, newest first, for searches by time. Empty drops it. */
    external fun indexDates(key: Long, paths: ByteArray)

    /**
     * [listing], which is in name order, sorted [by] a SORT_ constant. [stats] holds (size, mtime)
     * pairs for date and size, or is empty, and is put in the new order.
     */
    external fun sortListing(listing: ByteArray, by: Int, descending: Boolean, stats: LongArray): ByteArray

    /** Cancels every search whose ticket is less than or equal to [ticket]. */
    external fun indexCancel(ticket: Int)

    /** Packed list from the index for [path], or a packed error if not in index. */
    external fun indexList(path: ByteArray, flags: Int): ByteArray
}
