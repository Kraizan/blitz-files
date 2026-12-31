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

    /**
     * Packed paths of up to [most] documents to read, newest first; size and time in [stats]. An
     * entry's type is 1 if it has been read and only its title is wanted.
     */
    external fun pending(most: Int, stats: LongArray): ByteArray

    /**
     * Keeps what was read of one document for [commit] to write. [title] is null if it wasn't
     * looked for; for one read before, it is all that is taken.
     */
    external fun add(
        path: ByteArray, size: Long, mtime: Long, status: Int, pages: Array<String>,
        title: String?,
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

    /**
     * For each path of a packed list: an i32 count, a byte for each (1 if its name says
     * nothing), then each title, empty where there is none, followed by a newline. [stats] gets
     * each one's size and time as it was read, or -1. One in the recycle bin is found by the path
     * it was at. No disk access, but off the main thread all the same. [Documents.open] first.
     */
    external fun titles(paths: ByteArray, stats: LongArray): ByteArray

    /** [READ], [EMPTY] and so on for the file at [path]; 0 if it hasn't been read. */
    external fun status(path: ByteArray): Int

    /**
     * The documents most like the one at [path], copies of it first: an i32 length, a packed
     * list that long whose type is 1 for a copy, then an f32 likeness for each entry. None for
     * a document with no text. Cancelled by [NativeCore.indexCancel].
     */
    external fun similar(path: ByteArray, limit: Int, ticket: Int): ByteArray

    /**
     * What could be a collection. [members] packs the files of the user's collections, each
     * one's type saying which. An i32 count, then for each: an i32 collection (-1 for a
     * series), an i32 length and a name, an i32 length and a packed list of files.
     */
    external fun suggest(members: ByteArray): ByteArray
}
