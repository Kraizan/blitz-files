package app.blitzfiles

/**
 * JNI over the native scan behind "Free up space"; see native/src/cleanup.rs for the encodings.
 * All but [start] and [cancel] block, and return null or -1 if cancelled or refused.
 */
object NativeCleanup {
    init {
        System.loadLibrary("blitz")
    }

    external fun start(): Long
    external fun cancel(scan: Long)
    external fun survey(
        scan: Long, root: ByteArray, downloads: ByteArray, large: Long, oldBefore: Long,
        unusedBefore: Long, leastDuplicate: Long,
    ): ByteArray?
    /** The same as last time if the duplicates would be; 0 if unknown. */
    external fun duplicatesKey(scan: Long): Long
    external fun duplicates(scan: Long): ByteArray?
    /** The photos of what was surveyed, newest first; handed over once. */
    external fun photos(scan: Long): ByteArray?
    external fun binBytes(root: ByteArray): Long
}
