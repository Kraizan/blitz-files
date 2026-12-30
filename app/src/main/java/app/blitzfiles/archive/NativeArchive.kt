package app.blitzfiles.archive

/** ZIP files in the native library; see native/src/archive.rs for the encodings. */
object NativeArchive {
    init {
        System.loadLibrary("blitz")
    }

    /** What the folder [inner] of [zip] holds, from its central directory, in name order. */
    external fun list(zip: ByteArray, inner: ByteArray): ByteArray?

    /** [chosen] is a packed list of paths inside [zip], empty for all; [password] empty for none. */
    external fun extract(
        job: Long, zip: ByteArray, chosen: ByteArray, dest: ByteArray, password: ByteArray,
    ): ByteArray?

    external fun compress(job: Long, sources: ByteArray, dest: ByteArray, name: ByteArray): ByteArray?

    /** One file into [out], in the app's cache. 0, or what went wrong. */
    external fun extractToFile(
        job: Long, zip: ByteArray, inner: ByteArray, out: ByteArray, password: ByteArray,
    ): Int
}
