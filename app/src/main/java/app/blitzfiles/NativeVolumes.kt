package app.blitzfiles

/** JNI over the cards and drives; see native/src/volumes.rs. */
object NativeVolumes {
    /** The type byte of a volume known to be FAT32. */
    const val FAT32 = 1

    init {
        System.loadLibrary("blitz")
    }

    /** The volumes that are there: a packed list of roots, each typed 0 or [FAT32]. */
    external fun set(roots: ByteArray): Int
    /** Loads a volume's cached index. Its entry count, 0 without a cache, or -errno. */
    external fun indexOpen(cacheFile: ByteArray, root: ByteArray): Int
    external fun indexRefresh(cacheFile: ByteArray, root: ByteArray): Int
}
