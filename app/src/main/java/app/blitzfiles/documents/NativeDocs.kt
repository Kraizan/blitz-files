package app.blitzfiles.documents

import app.blitzfiles.NativeCore

/** JNI surface of the index of documents. Every call but [search] may wait for a write. */
object NativeDocs {
    const val READ = 1
    const val EMPTY = 2
    const val LOCKED = 3
    const val FAILED = 4

    init {
        // Loads the library.
        NativeCore.FLAG_SHOW_HIDDEN
    }

    /**
     * Opens the index in [dir]. With [write], as in Blitz's own process, a damaged one is
     * emptied; without, it is only read.
     */
    external fun open(dir: ByteArray, write: Boolean): Int

    /** Forgets everything read and removes [dir]. */
    external fun clear(dir: ByteArray): Int

    /**
     * Brings the documents in line with the name index of [root]; with [read], PDFs are marked
     * to be read. 1 if anything changed, or -errno: -2 without a name index.
     */
    external fun sync(root: ByteArray, read: Boolean): Int

    /** Packed paths of up to [most] documents to read, newest first; size and time in [stats]. */
    external fun pending(most: Int, stats: LongArray): ByteArray

    /** Keeps what was read of one document for [commit] to write. */
    external fun add(
        path: ByteArray, size: Long, mtime: Long, status: Int, pages: Array<String>,
    ): Int

    /** Writes what was added, or returns -errno and drops it. */
    external fun commit(): Int

    /** (PDFs, searchable, to be read, documents, bytes, generation). */
    external fun stats(out: LongArray): Int

    /**
     * Documents that have every word: an i32 length, a packed list that long, a page byte for
     * each entry, then each one's matching word, newline after newline. Cancelled by
     * [NativeCore.indexCancel].
     */
    external fun search(
        query: ByteArray, limit: Int, ticket: Int, types: Int, sources: ByteArray,
        bounds: LongArray, order: Int,
    ): ByteArray

    /** The groups found, as `GroupData.parse` reads them. */
    external fun groups(useText: Boolean): ByteArray
}
