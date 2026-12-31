package app.blitzfiles.cleanup

import android.content.Context
import android.os.Process
import app.blitzfiles.NativeCleanup
import app.blitzfiles.core.Perf
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.Turns
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.isWithin
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.storageRootPath
import java.io.File
import java.util.concurrent.locks.ReentrantLock

private const val LARGE_BYTES = 100_000_000L
private const val OLD_DAYS = 90
/** Any file not changed for this long, and not opened in Blitz, is an old one. */
private const val UNUSED_DAYS = 365
internal const val SECONDS_A_DAY = 86_400L
/** Smaller files aren't looked at for duplicates. */
private const val LEAST_DUPLICATE = 64 * 1024L
/** What one pass over storage gives, in the order it gives it. */
private val SURVEYED = listOf(Section.LARGE, Section.OLD_DOWNLOADS, Section.APKS, Section.OLD_FILES)

/**
 * One look for what could be freed: the survey, the duplicates, then the photos, saving what it
 * has as it goes. For the screen and for [CleanupJob], one at a time.
 */
class CleanupScan(context: Context, private val gate: Gate) {
    interface Listener {
        /** What was found last, before anything is looked at. */
        fun loaded(last: Stored) {}
        /** A section as it now is. */
        fun found(section: Section, items: List<Item>) {}
        /** The survey and the duplicates are done; photos are next. */
        fun surveyed() {}
        /** Every photo has been compared. */
        fun compared() {}
    }

    private val app = context.applicationContext
    private val id = NativeCleanup.start()
    @Volatile
    private var stopped = false
    private val sections = HashMap<Section, List<Item>>()

    private val findings get() = File(app.noBackupFilesDir, "cleanup/findings")

    /** From any thread. What is done is kept, and the next run goes on from there. */
    fun stop() {
        stopped = true
        NativeCleanup.cancel(id)
        Turns.wake()
        gate.wake()
    }

    /** Blocking, on a thread of its own. */
    fun run(listener: Listener) {
        val from = Perf.now()
        var last = Stored.read(findings)
        listener.loaded(last)
        Perf.log("cleanupStored ms=${Perf.ms(from)} files=${last.sections.values.sumOf { it.size }}")
        // Behind everything else, and gentle with storage.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        // Deleted or written to since: left out before the new look has got to them.
        for ((section, items) in last.sections) {
            var there = unchanged(items)
            if (section == Section.OLD_FILES) there = notOpened(there)
            if (there.size != items.size) listener.found(section, there)
        }
        // One at a time writes the files: one just stopped may still be finishing.
        if (!lock.tryLock()) {
            lock.lock()
            last = Stored.read(findings)
        }
        try {
            if (!stopped) look(last, listener)
        } finally {
            lock.unlock()
            NativeCleanup.cancel(id)
        }
    }

    private fun look(last: Stored, listener: Listener) {
        var from = Perf.now()
        fun lap(phase: String, more: String = "") {
            Perf.log("$phase ms=${Perf.ms(from)}$more")
            from = Perf.now()
        }
        Volumes.await()
        val roots = listOf(storageRootPath().toByteArray()) + Volumes.list.map { it.root }
        val now = System.currentTimeMillis() / 1000
        val downloads = StorageFolders.DOWNLOAD.toByteArray()
        val surveyed = SURVEYED.map { ArrayList<Item>() }
        val covered = ArrayList<ByteArray>()
        fun publish(section: Section, items: List<Item>) {
            sections[section] = items
            listener.found(section, items)
        }
        // Internal storage first: with nothing to show yet, its files show while a slow card is
        // still being read.
        for (root in roots) {
            val data = NativeCleanup.survey(id, root, downloads, LARGE_BYTES,
                now - OLD_DAYS * SECONDS_A_DAY, now - UNUSED_DAYS * SECONDS_A_DAY, LEAST_DUPLICATE)
            if (stopped) return
            if (data == null) if (covered.isEmpty()) return else continue
            covered.add(root)
            Findings.read(data, SURVEYED.size).forEachIndexed { i, items ->
                surveyed[i].addAll(items)
            }
            if (last.sections.isEmpty()) SURVEYED.forEachIndexed { i, section ->
                // The old files wait for the duplicates, which they leave out.
                if (section != Section.OLD_FILES) publish(section, biggestFirst(surveyed[i]))
            }
        }
        SURVEYED.forEachIndexed { i, section ->
            if (section != Section.OLD_FILES) publish(section, biggestFirst(surveyed[i]))
        }
        lap("cleanupSurvey")
        // The same files of one size as last time are not read through again.
        val key = NativeCleanup.duplicatesKey(id)
        val kept = last.sections[Section.DUPLICATES]?.takeIf { key != 0L && key == last.duplicatesKey }
        val twins = kept
            ?: NativeCleanup.duplicates(id)?.let { Findings.read(it, 1).single() }
            ?: return
        publish(Section.DUPLICATES, twins)
        lap("cleanupFiles", " readAgain=${kept == null}")
        val elsewhere = sections.values.flatten().mapTo(HashSet()) { keyOf(it.path) }
        publish(Section.OLD_FILES,
            notOpened(biggestFirst(surveyed.last())).filter { keyOf(it.path) !in elsewhere })
        var done = last.photosDone
        var written = last
        fun save() {
            if (Section.SIMILAR !in sections) {
                last.sections[Section.SIMILAR]?.let { sections[Section.SIMILAR] = it }
            }
            val next = Stored(HashMap(sections), key, done)
            if (!next.sameAs(written) && next.write(findings)) written = next
        }
        save()
        listener.surveyed()

        val photos = NativeCleanup.photos(id)?.let { Findings.read(it, 1).single() }
            .orEmpty().distinctBy { keyOf(it.path) }
        if (stopped) return
        val scan = PhotoScan(File(app.noBackupFilesDir, "cleanup/photos"),
            File(app.cacheDir, "photo-prints"), Decoding(), gate, { stopped },
            { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) })
        val all = scan.run(photos,
            again = !last.photosDone || Section.SIMILAR !in last.sections,
            asTheyCome = !last.photosDone,
            elsewhere = { path -> covered.none { isWithin(path, it) } }) {
            publish(Section.SIMILAR, it)
            // Before the photos are noted as done, so that the two can't part ways.
            save()
        }
        lap("cleanupPhotos",
            " photos=${photos.size} decoded=${scan.looked} compared=${scan.compared} done=$all")
        if (!all || stopped) return
        done = true
        save()
        listener.compared()
    }

    private fun notOpened(items: List<Item>): List<Item> {
        val opened = OpenedLog(Opened.file(app)).openedSince(System.currentTimeMillis() / 1000)
        return items.filterNot { opened(it.path) }
    }

    /** The test build's pretend card lies inside internal storage, which lists its files too. */
    private fun biggestFirst(items: List<Item>) =
        items.distinctBy { keyOf(it.path) }.sortedByDescending { it.size }

    private companion object {
        val lock = ReentrantLock()
    }
}
