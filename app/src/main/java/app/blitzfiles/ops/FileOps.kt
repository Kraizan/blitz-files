package app.blitzfiles.ops

import app.blitzfiles.core.nameIn
import java.util.concurrent.atomic.AtomicBoolean

/** What to do when the destination name is taken. */
enum class Conflict {
    SKIP,
    /** Uses "name (1).ext", "name (2).ext", and so on. */
    KEEP_BOTH,
    /** Moves the existing item to the recycle bin first. */
    REPLACE,
    /**
     * A folder meeting a folder is merged with it, in a copy or move. The three say what happens
     * to every other clash: as [SKIP], as [KEEP_BOTH], or as [REPLACE] where a file meets a file.
     */
    MERGE_SKIP, MERGE_KEEP_BOTH, MERGE_REPLACE,
}

/**
 * INSIDE_REPLACED: Replace would have taken away another of the items being moved.
 * KEPT: a move to another volume copied the item but left some or all of the original.
 */
enum class SkipReason {
    EXISTS, SAME_ITEM, SYMLINK, SPECIAL, NO_RECORD, CANCELLED, INSIDE_REPLACED, KEPT,
    /** Of a ZIP file's entries: see native/ops/src/lib.rs. */
    UNSAFE, DAMAGED, UNSUPPORTED,
    /** Inside a merged folder: nothing was done with this entry. */
    FAILED,
    /** Not moved back: it is not as it was when it was moved. */
    CHANGED,
}

/** [error] is an errno value, for [SkipReason.FAILED]. */
class SkippedEntry(val path: ByteArray, val reason: SkipReason, val error: Int = 0)

/** What happened to one item. */
sealed class Outcome {
    /** Completely done; the item's final path. */
    class Done(val path: ByteArray) : Outcome()
    /** A folder was copied, but the listed things inside it were not. */
    class Partial(val path: ByteArray, val skipped: List<SkippedEntry>) : Outcome()
    /** The item is at [path], but storage did not confirm it is on disk. Never counts as done. */
    class Unconfirmed(val path: ByteArray, val skipped: List<SkippedEntry>, val error: Int) : Outcome()
    /** Nothing was done. */
    class Skipped(val reason: SkipReason) : Outcome()
    /** Nothing was done; an errno value. */
    class Failed(val error: Int) : Outcome()
}

class Progress(val bytesDone: Long, val bytesTotal: Long, val filesDone: Long, val filesTotal: Long)

enum class TrashKind { FILE, FOLDER, SYMLINK, OTHER }

class TrashItem(
    val id: ByteArray,
    /** Null when the item has no readable record. */
    val originalPath: ByteArray?,
    /** Seconds since 1970; null when the item has no readable record. */
    val deletedAt: Long?,
    /** Set when the record could not be read (an errno value): trying again may work. */
    val recordError: Int?,
    val kind: TrashKind,
    /** Deleting it forever was interrupted: some of its files are gone. */
    val incomplete: Boolean = false,
    /** Where the bin keeps it, to read its size and picture. */
    val storedAt: ByteArray = ByteArray(0),
)

/** The name to show, and the one a restore gives an item without a record. */
fun TrashItem.name(): ByteArray {
    originalPath?.let { return nameIn(it) }
    // An id is "<batch>~<name>".
    return id.copyOfRange(id.indexOf('~'.code.toByte()) + 1, id.size)
}

/** Nothing is known: the item may or may not have been acted on. */
fun unknownOutcome() = Outcome.Unconfirmed(ByteArray(0), emptyList(), 0)

sealed class Listed<T> {
    class Ok<T>(val items: List<T>) : Listed<T>()
    class Failed<T>(val error: Int) : Listed<T>()
}

/**
 * Every change to storage goes through here; the app has no other way to write user files. It
 * mirrors the `blitz-ops` library. All calls block and must run off the main thread. Calls that take
 * several items return exactly one [Outcome] for each, in order.
 *
 * `blitz-ops` has no progress or cancel for trash, restore and deleteForever. They are provided by
 * working through the items in batches.
 */
interface FileOps {
    fun rename(path: ByteArray, newName: ByteArray): Outcome

    fun createDir(parent: ByteArray, name: ByteArray): Outcome

    fun copy(
        sources: List<ByteArray>, destDir: ByteArray, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    fun moveTo(
        sources: List<ByteArray>, destDir: ByteArray, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    /** What tells each item from any other, for [putBack] after a move or rename. */
    fun stamps(paths: List<ByteArray>): List<ByteArray>

    /**
     * Gives each of [now] its path in [was] again, only if it still has its stamp. Nothing is
     * replaced.
     */
    fun putBack(
        now: List<ByteArray>, stamps: List<ByteArray>, was: List<ByteArray>,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    /** Done carries the item's path inside the bin; its last component is the id. */
    fun trash(
        paths: List<ByteArray>, progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    fun listTrash(): Listed<TrashItem>

    fun restore(
        ids: List<ByteArray>, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    fun restoreTo(
        ids: List<ByteArray>, destDir: ByteArray, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    /** The only call that permanently removes user data. */
    fun deleteForever(
        ids: List<ByteArray>, progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    /**
     * Extracts [inner] of a ZIP file, or all of it, into a new folder in [destDir]. Done carries
     * the folder's path.
     */
    fun extract(
        zip: ByteArray, inner: List<ByteArray>, destDir: ByteArray, password: ByteArray?,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): Outcome

    /** Puts the sources into a new ZIP file in [destDir]. Done carries the ZIP's path. */
    fun compress(
        sources: List<ByteArray>, destDir: ByteArray, name: ByteArray,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ): List<Outcome>

    /** Temporary copies that a killed copy left behind. */
    fun listLeftovers(): Listed<ByteArray>
}

const val ENOENT = 2
const val EIO = 5
const val ENODEV = 19
