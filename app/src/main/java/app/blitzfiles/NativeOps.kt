package app.blitzfiles

/**
 * JNI over `blitz-ops`; see native/src/ops.rs for the encodings. A null result means that something
 * went wrong too badly to say what was done.
 */
object NativeOps {
    init {
        System.loadLibrary("blitz")
    }

    /** Makes the process's one instance for [root] and returns the root it acts under. */
    external fun root(root: ByteArray): ByteArray?
    external fun jobStart(): Long
    external fun jobCancel(job: Long)
    external fun jobProgress(job: Long, out: LongArray)
    external fun jobEnd(job: Long)
    external fun rename(path: ByteArray, newName: ByteArray): ByteArray?
    external fun createDir(parent: ByteArray, name: ByteArray): ByteArray?
    external fun copy(job: Long, sources: ByteArray, dest: ByteArray, onConflict: Int): ByteArray?
    external fun moveTo(job: Long, sources: ByteArray, dest: ByteArray, onConflict: Int): ByteArray?
    external fun stamps(paths: ByteArray): ByteArray?
    external fun putBack(job: Long, now: ByteArray, stamps: ByteArray, was: ByteArray): ByteArray?
    external fun trash(job: Long, paths: ByteArray): ByteArray?
    external fun restore(job: Long, ids: ByteArray, onConflict: Int): ByteArray?
    external fun restoreTo(job: Long, ids: ByteArray, dest: ByteArray, onConflict: Int): ByteArray?
    external fun deleteForever(job: Long, ids: ByteArray): ByteArray?
    external fun listTrash(): ByteArray?
    external fun listLeftovers(): ByteArray?
}
