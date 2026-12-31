package app.blitzfiles.archive

/** ZIP, RAR and 7z files in the native library (RAR and 7z are only read); see native/src/archive.rs for the encodings. */
object NativeArchive {
    init {
        System.loadLibrary("blitz")
    }

    /**
     * What the folder [inner] of [zip] holds, in name order, from the archive's list of files.
     * [password] is for a list that is itself encrypted, empty for none.
     */
    external fun list(zip: ByteArray, inner: ByteArray, password: ByteArray): ByteArray?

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
