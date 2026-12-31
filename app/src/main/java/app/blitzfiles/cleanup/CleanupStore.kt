package app.blitzfiles.cleanup

import android.annotation.SuppressLint
import android.content.Context
import app.blitzfiles.NativeCleanup
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.packList
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.home.Category
import app.blitzfiles.home.CategoryFiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The longest the first frame waits for what was found last, which takes a few ms to read. */
private const val FIRST_FRAME_MILLIS = 50L

// What it holds of a scan has only the application's context.
@SuppressLint("StaticFieldLeak")
/**
 * What "Free up space" knows while the app runs, and its scan, which goes on when the screen is
 * left. It outlives the activity. Main thread only, but for what says otherwise.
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
    /** Storage is being looked through for the sections other than similar photos. */
    var scanning = false
        private set
    /** Whether there is a result to show, from this visit or an earlier one. */
    var known = false
        private set
    /** The photos haven't all been compared even once. */
    var comparing = false
        private set
    /** Counts the changes to each section, so that its list knows to be made again. */
    private val changes = IntArray(Section.entries.size)
    var onChange: (() -> Unit)? = null

    private var scan: CleanupScan? = null
    private var pastSurvey = false
    private val gate = Gate()

    /** While the app is off screen, photos wait. */
    fun pause(on: Boolean) = gate.shut(on)

    /** Anything the user does goes first. */
    fun touched() = gate.touched()

    fun changes(section: Section) = changes[section.ordinal]

    fun open(from: ByteArray, context: Context) {
        open = true
        origin = from
        countBin()
        // One that is still looking through storage goes on. One on the photos starts over, to
        // see what is new: what it has compared is kept.
        if (scan != null && !pastSurvey) return
        stop()
        findings = findings.copy()
        start(context.applicationContext)
    }

    /** Back in front with the screen open: a scan that the job stopped is taken up again. */
    fun resume(context: Context) {
        if (open && comparing && scan == null) start(context.applicationContext)
    }

    private fun start(context: Context) {
        CleanupJob.stopRunning()
        val run = CleanupScan(context, gate)
        scan = run
        scanning = true
        pastSurvey = false
        fun post(change: () -> Unit) {
            Work.main.post {
                if (scan !== run) return@post
                change()
                onChange?.invoke()
            }
        }
        val read = CountDownLatch(1)
        var early: Stored? = null
        Thread({
            run.run(object : CleanupScan.Listener {
                override fun loaded(last: Stored) {
                    early = last
                    read.countDown()
                    post { show(last) }
                }

                override fun found(section: Section, items: List<Item>) =
                    post { put(section, items) }

                override fun surveyed() = post {
                    scanning = false
                    pastSurvey = true
                    known = true
                }

                override fun compared() = post {
                    comparing = false
                    // So that an empty list says it has looked everywhere.
                    changes[Section.SIMILAR.ordinal]++
                }
            })
            read.countDown()
            post {
                scan = null
                scanning = false
            }
        }, "blitz-cleanup").start()
        // In the first frame, if nothing is held from an earlier visit.
        if (!known) {
            try {
                if (read.await(FIRST_FRAME_MILLIS, TimeUnit.MILLISECONDS)) early?.let(::show)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /** What was found last, unless something newer is held already. */
    private fun show(stored: Stored) {
        if (known) return
        comparing = !stored.photosDone
        if (stored.sections.isEmpty()) return
        stored.sections.forEach(::put)
        known = true
    }

    private fun put(section: Section, items: List<Item>) {
        if (findings.has(section) && sameItems(findings.all(section), items)) return
        findings.put(section, items)
        changes[section.ordinal]++
    }

    /** The screen is left. A scan under way goes on. */
    fun close() {
        open = false
    }

    /** Stops the scan, keeping what it has done. */
    fun stop() {
        scan?.stop()
        scan = null
        scanning = false
    }

    private fun roots() =
        listOf(storageRootPath().toByteArray()) + Volumes.list.map { it.root }

    /**
     * Drops the files that are gone or changed, as after time away, then runs [done]. The scan
     * isn't made again for new ones.
     */
    fun prune(done: () -> Unit) {
        val found = findings
        Work.count.execute {
            val stale = Section.entries.associateWith { section ->
                val items = found.items(section)
                val there = unchanged(items).toHashSet()
                items.filterNot { it in there }.toHashSet()
            }
            Work.main.post {
                if (findings !== found) return@post
                var any = false
                for ((section, gone) in stale) if (gone.isNotEmpty()) {
                    put(section, found.all(section).filterNot { it in gone })
                    any = true
                }
                if (any) {
                    countBin()
                    onChange?.invoke()
                }
                done()
            }
        }
    }

    /** The bin has changed. */
    fun countBin() {
        Work.count.execute {
            Volumes.await()
            val bytes = roots().sumOf { maxOf(0L, NativeCleanup.binBytes(it)) }
            Work.main.post {
                if (bytes == binBytes) return@post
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
        Category.OLD_FILES -> Section.OLD_FILES
        else -> Section.APKS
    }

    /** A section as the list shows it. Called off the main thread. */
    fun files(category: Category): CategoryFiles {
        val section = sectionOf(category)
        // Checked again as they are listed, before anything can be ticked.
        var items = unchanged(findings.items(section))
        if (section.inSets) {
            val counts = items.groupingBy { it.set }.eachCount()
            items = items.filter { counts.getValue(it.set) > 1 }
        }
        return CategoryFiles(
            packList(items.map { it.path }),
            LongArray(items.size) { items[it].time },
            LongArray(items.size) { items[it].size },
            if (section.inSets) IntArray(items.size) { items[it].set } else null,
        )
    }
}
