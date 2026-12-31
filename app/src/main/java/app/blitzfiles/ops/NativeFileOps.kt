package app.blitzfiles.ops

import app.blitzfiles.core.Volumes
import app.blitzfiles.NativeOps
import app.blitzfiles.archive.NativeArchive
import app.blitzfiles.core.Work
import app.blitzfiles.core.packList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

private const val EPERM = 1
// What became of each item: see native/src/ops.rs, which a test holds to these.
internal const val TAG_DONE = 0
internal const val TAG_PARTIAL = 1
internal const val TAG_UNCONFIRMED = 2
internal const val TAG_SKIPPED = 3
internal const val TAG_FAILED = 4
/** How often progress is read and Cancel passed on: 10 times a second. */
private const val TICK_MS = 100L

private fun reader(data: ByteArray) = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

private fun ByteBuffer.bytes() = ByteArray(int).also { get(it) }

/** [FileOps] over the native library, for the one storage root [root]. */
class NativeFileOps(private val root: () -> ByteArray) : FileOps {
    /** Whether the engine acts under the root this app expects. Nothing is changed unless so. */
    private fun confirmed(): Boolean {
        val expected = root()
        Volumes.await()
        return NativeOps.root(expected)?.contentEquals(expected) == true
    }

    private fun decode(data: ByteArray?, count: Int): List<Outcome> {
        val unknown = { List<Outcome>(count) { unknownOutcome() } }
        if (data == null) return unknown()
        return try {
            val from = reader(data)
            val status = from.int
            if (status < 0) return List(count) { Outcome.Failed(-status) }
            if (from.int != count) return unknown()
            List(count) {
                val tag = from.get().toInt()
                val code = from.int
                val path = from.bytes()
                val skipped = List(from.int) {
                    val entry = from.bytes()
                    val reason = SkipReason.entries[from.get().toInt()]
                    SkippedEntry(entry, reason, if (reason == SkipReason.FAILED) from.int else 0)
                }
                when (tag) {
                    TAG_DONE -> Outcome.Done(path)
                    TAG_PARTIAL -> Outcome.Partial(path, skipped)
                    TAG_SKIPPED -> Outcome.Skipped(SkipReason.entries[code])
                    TAG_FAILED -> Outcome.Failed(code)
                    else -> Outcome.Unconfirmed(path, skipped, code)
                }
            }
        } catch (e: RuntimeException) {
            unknown()
        }
    }

    private fun change(count: Int, call: () -> ByteArray?): List<Outcome> =
        if (!confirmed()) List(count) { Outcome.Failed(EPERM) } else decode(call(), count)

    /** [change] with progress and cancel, both handled on the main thread while [call] runs. */
    private fun job(
        count: Int, progress: (Progress) -> Unit, cancel: AtomicBoolean,
        call: (Long) -> ByteArray?,
    ): List<Outcome> = change(count) {
        val id = NativeOps.jobStart()
        val values = LongArray(4)
        val tick = object : Runnable {
            override fun run() {
                if (cancel.get()) NativeOps.jobCancel(id)
                NativeOps.jobProgress(id, values)
                if (values[1] > 0 || values[3] > 0) {
                    progress(Progress(values[0], values[1], values[2], values[3]))
                }
                Work.main.postDelayed(this, TICK_MS)
            }
        }
        if (cancel.get()) NativeOps.jobCancel(id)
        Work.main.post(tick)
        try {
            call(id)
        } finally {
            Work.main.post {
                Work.main.removeCallbacks(tick)
                NativeOps.jobEnd(id)
            }
        }
    }

    override fun rename(path: ByteArray, newName: ByteArray) =
        change(1) { NativeOps.rename(path, newName) }.single()

    override fun createDir(parent: ByteArray, name: ByteArray) =
        change(1) { NativeOps.createDir(parent, name) }.single()

    override fun copy(
        sources: List<ByteArray>, destDir: ByteArray, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(sources.size, progress, cancel) {
        NativeOps.copy(it, packList(sources), destDir, onConflict.ordinal)
    }

    override fun moveTo(
        sources: List<ByteArray>, destDir: ByteArray, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(sources.size, progress, cancel) {
        NativeOps.moveTo(it, packList(sources), destDir, onConflict.ordinal)
    }

    override fun stamps(paths: List<ByteArray>): List<ByteArray> {
        val found = list({ NativeOps.stamps(packList(paths)) }) { it.bytes() }
        return (found as? Listed.Ok)?.items ?: emptyList()
    }

    override fun putBack(
        now: List<ByteArray>, stamps: List<ByteArray>, was: List<ByteArray>,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(now.size, progress, cancel) {
        NativeOps.putBack(it, packList(now), packList(stamps), packList(was))
    }

    override fun trash(
        paths: List<ByteArray>, progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(paths.size, progress, cancel) { NativeOps.trash(it, packList(paths)) }

    override fun restore(
        ids: List<ByteArray>, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(ids.size, progress, cancel) {
        NativeOps.restore(it, packList(ids), onConflict.ordinal)
    }

    override fun restoreTo(
        ids: List<ByteArray>, destDir: ByteArray, onConflict: Conflict,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(ids.size, progress, cancel) {
        NativeOps.restoreTo(it, packList(ids), destDir, onConflict.ordinal)
    }

    override fun deleteForever(
        ids: List<ByteArray>, progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(ids.size, progress, cancel) { NativeOps.deleteForever(it, packList(ids)) }

    override fun extract(
        zip: ByteArray, inner: List<ByteArray>, destDir: ByteArray, password: ByteArray?,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(1, progress, cancel) {
        NativeArchive.extract(it, zip, packList(inner), destDir, password ?: ByteArray(0))
    }.single()

    override fun compress(
        sources: List<ByteArray>, destDir: ByteArray, name: ByteArray,
        progress: (Progress) -> Unit, cancel: AtomicBoolean,
    ) = job(sources.size, progress, cancel) {
        NativeArchive.compress(it, packList(sources), destDir, name)
    }

    private fun <T> list(data: () -> ByteArray?, read: (ByteBuffer) -> T): Listed<T> {
        if (!confirmed()) return Listed.Failed(EPERM)
        val found = data() ?: return Listed.Failed(EIO)
        return try {
            val from = reader(found)
            val status = from.int
            if (status < 0) Listed.Failed(-status)
            else Listed.Ok(List(from.int) { read(from) })
        } catch (e: RuntimeException) {
            Listed.Failed(EIO)
        }
    }

    override fun listTrash(): Listed<TrashItem> = list(NativeOps::listTrash) { from ->
        val id = from.bytes()
        val hasPath = from.get().toInt() != 0
        val path = from.bytes()
        val at = from.long
        val error = from.int
        TrashItem(id, path.takeIf { hasPath }, at.takeIf { it >= 0 }, error.takeIf { it != 0 },
            TrashKind.entries[from.get().toInt()], incomplete = from.get().toInt() != 0,
            storedAt = from.bytes())
    }

    override fun listLeftovers(): Listed<ByteArray> = list(NativeOps::listLeftovers) { it.bytes() }
}
