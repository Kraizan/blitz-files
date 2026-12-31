package app.blitzfiles.cleanup

import android.content.Context
import android.os.Process
import app.blitzfiles.NativeCore
import app.blitzfiles.NativeCleanup
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.home.Category
import app.blitzfiles.home.CategoryFiles
import java.io.File

private const val LARGE_BYTES = 100_000_000L
private const val OLD_DAYS = 90
private const val SECONDS_A_DAY = 86_400L
/** The photos' fingerprints, among what Android may clear away. */
private const val PRINTS = "photo-prints"
/** Smaller files aren't looked at for duplicates. */
private const val LEAST_DUPLICATE = 64 * 1024L
/** Large files, old downloads and APK files come from one pass. */
private val SURVEYED = listOf(Section.LARGE, Section.OLD_DOWNLOADS, Section.APKS)

/**
 * "Free up space" while it is open: its scan and what that found. It outlives the activity, so
 * that a change of theme doesn't start over. Main thread only, but for the scan's own thread.
 */
object CleanupStore {
    var open = false
        private set
    /** Where it was opened from, which it lies over. */
    var origin = ByteArray(0)
        private set
    @Volatile
    var findings = Findings()
        private set
    /** The bytes in the recycle bin, or -1 until known. */
    var binBytes = -1L
        private set
    var scanning = false
        private set
    /** Photos are being compared: [compared] of [toCompare] so far. */
    var comparing = false
        private set
    var compared = 0
        private set
    var toCompare = 0
        private set
    /** Counts the changes to the similar photos, so that their list knows to be made again. */
    var similarChanges = 0
        private set
    var onChange: (() -> Unit)? = null

    @Volatile
    private var scan = 0L
    private val gate = Gate()

    /** While the app is off screen, photos wait. */
    fun pause(on: Boolean) = gate.shut(on)

    fun open(from: ByteArray, context: Context) {
        close()
        open = true
        origin = from
        scanning = true
        val id = NativeCleanup.start()
        scan = id
        Thread({
            // Behind everything else, and gentle with storage.
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            fun post(change: () -> Unit) = Work.main.post {
                if (scan != id) return@post
                change()
                onChange?.invoke()
            }
            Volumes.await()
            val roots = roots()
            val bin = binOf(roots)
            post { binBytes = bin }
            val now = System.currentTimeMillis() / 1000
            val downloads = StorageFolders.DOWNLOAD.toByteArray()
            val sections = SURVEYED.map { ArrayList<Item>() }
            // Internal storage first: its files show while a slow card is still being read.
            for (root in roots) {
                val found = NativeCleanup.survey(id, root, downloads, LARGE_BYTES,
                    now - OLD_DAYS * SECONDS_A_DAY, LEAST_DUPLICATE) ?: continue
                Findings.read(found, SURVEYED.size).forEachIndexed { i, items ->
                    sections[i].addAll(items)
                }
                val soFar = sections.map(::biggestFirst)
                post { soFar.forEachIndexed { i, items -> findings.put(SURVEYED[i], items) } }
            }
            val twins = NativeCleanup.duplicates(id)?.let { Findings.read(it, 1).single() }
            post {
                twins?.let { findings.put(Section.DUPLICATES, it) }
                scanning = false
                comparing = true
            }
            // Last, so that no other list waits for it.
            compare(id, context, ::post)
        }, "blitz-cleanup").start()
    }

    private fun compare(id: Long, context: Context, post: (() -> Unit) -> Unit) {
        val photos = NativeCleanup.photos(id)?.let { Findings.read(it, 1).single() }
            .orEmpty().distinctBy { keyOf(it.path) }
        if (scan != id) return
        post { toCompare = photos.size }
        // One scan at a time writes the file: one just stopped may still be finishing.
        synchronized(gate.file) {
            if (scan != id) return
            val cache = PrintCache(File(context.cacheDir, PRINTS))
            try {
                PhotoScan(cache, photos, gate, { scan != id },
                    { done -> post { compared = done } },
                    { items ->
                        post {
                            findings.put(Section.SIMILAR, items)
                            similarChanges++
                        }
                    },
                ).run()
            } finally {
                cache.close()
            }
        }
        post {
            comparing = false
            // So that an empty list says it has looked everywhere.
            similarChanges++
        }
    }

    /** Stops the scan and forgets what it found. */
    fun close() {
        if (scan != 0L) NativeCleanup.cancel(scan)
        scan = 0
        open = false
        scanning = false
        findings = Findings()
        binBytes = -1
        comparing = false
        compared = 0
        toCompare = 0
        gate.wake()
    }

    private fun roots() =
        listOf(storageRootPath().toByteArray()) + Volumes.list.map { it.root }

    /** The bytes in the bins of all of [roots]. */
    private fun binOf(roots: List<ByteArray>) =
        roots.sumOf { maxOf(0L, NativeCleanup.binBytes(it)) }

    /** The test build's pretend card lies inside internal storage, which lists its files too. */
    private fun biggestFirst(items: List<Item>) =
        items.distinctBy { keyOf(it.path) }.sortedByDescending { it.size }

    /**
     * Drops the files that are no longer there, as after time away, then runs [done]. The scan
     * isn't made again for new ones.
     */
    fun prune(done: () -> Unit) {
        val id = scan
        val found = findings
        Work.count.execute {
            val paths = Section.entries.flatMap { found.items(it) }.map { it.path }
                .distinctBy(::keyOf)
            val gone = missing(paths)
            Work.main.post {
                if (scan != id) return@post
                if (gone.isNotEmpty()) {
                    found.drop(gone)
                    countBin()
                    onChange?.invoke()
                }
                done()
            }
        }
    }

    /** The keys of those of [paths] that storage no longer has. */
    private fun missing(paths: List<ByteArray>): List<String> {
        if (paths.isEmpty()) return emptyList()
        val values = LongArray(paths.size * 2)
        val root = storageRootPath().toByteArray()
        val read = NativeCore.statEntries(root, packList(paths), 0, paths.size, values)
        return (0 until maxOf(0, read)).filter { values[it * 2] < 0 && values[it * 2 + 1] < 0 }
            .map { keyOf(paths[it]) }
    }

    /** The bin has changed. */
    fun countBin() {
        val id = scan
        Work.count.execute {
            val bytes = binOf(roots())
            Work.main.post {
                if (scan != id) return@post
                binBytes = bytes
                onChange?.invoke()
            }
        }
    }

    fun sectionOf(category: Category) = when (category) {
        Category.DUPLICATES -> Section.DUPLICATES
        Category.SIMILAR_PHOTOS -> Section.SIMILAR
        Category.LARGE_FILES -> Section.LARGE
        Category.OLD_DOWNLOADS -> Section.OLD_DOWNLOADS
        else -> Section.APKS
    }

    /** A section as the list shows it. Called off the main thread. */
    fun files(category: Category): CategoryFiles {
        val section = sectionOf(category)
        val items = findings.items(section)
        return CategoryFiles(
            packList(items.map { it.path }),
            LongArray(items.size) { items[it].time },
            LongArray(items.size) { items[it].size },
            if (section.inSets) IntArray(items.size) { items[it].set } else null,
        )
    }
}
