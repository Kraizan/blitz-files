package app.blitzfiles.cleanup

import android.os.Process
import app.blitzfiles.NativeCleanup
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.packList
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.home.Category
import app.blitzfiles.home.CategoryFiles

private const val LARGE_BYTES = 100_000_000L
private const val OLD_DAYS = 90
private const val SECONDS_A_DAY = 86_400L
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
    var onChange: (() -> Unit)? = null

    private var scan = 0L

    fun open(from: ByteArray) {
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
            }
        }, "blitz-cleanup").start()
    }

    /** Stops the scan and forgets what it found. */
    fun close() {
        if (scan != 0L) NativeCleanup.cancel(scan)
        scan = 0
        open = false
        scanning = false
        findings = Findings()
        binBytes = -1
    }

    private fun roots() =
        listOf(storageRootPath().toByteArray()) + Volumes.list.map { it.root }

    /** The bytes in the bins of all of [roots]. */
    private fun binOf(roots: List<ByteArray>) =
        roots.sumOf { maxOf(0L, NativeCleanup.binBytes(it)) }

    /** The test build's pretend card lies inside internal storage, which lists its files too. */
    private fun biggestFirst(items: List<Item>) =
        items.distinctBy { keyOf(it.path) }.sortedByDescending { it.size }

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
        Category.LARGE_FILES -> Section.LARGE
        Category.OLD_DOWNLOADS -> Section.OLD_DOWNLOADS
        else -> Section.APKS
    }

    /** A section as the list shows it. Called off the main thread. */
    fun files(category: Category): CategoryFiles {
        val items = findings.items(sectionOf(category))
        return CategoryFiles(
            packList(items.map { it.path }),
            LongArray(items.size) { items[it].time },
            LongArray(items.size) { items[it].size },
            if (category == Category.DUPLICATES) IntArray(items.size) { items[it].set } else null,
        )
    }
}
