package app.blitzfiles.cleanup

import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** [PhotoScan] over made-up photos, with its two files in [folder]. */
class Scans(private val folder: File, shots: List<MadeUp.Shot>) {
    private val prints = shots.associate { String(it.item.path) to it.print }
    val decodes = AtomicInteger()
    val memo = File(folder, "photos")
    val cache = File(folder, "prints")
    /** As the last run that told of any sets left them. */
    var sets = emptyList<String>()
        private set
    var compared = 0
        private set
    var told = 0
        private set
    /** As when files can't be read for now. */
    var unreadable = false

    private val sight = object : Sight {
        override fun look(item: Item): Sight.Looked {
            decodes.incrementAndGet()
            return Sight.Looked(prints.getValue(String(item.path)))
        }

        // Of one scene's page, so that its shots read the same.
        override fun detail(photo: Photo) = if (unreadable) null
            else Detail(64, 64, ByteArray(64 * 64) { (it % 7 * 30).toByte() })

        /** Copies are those of one size and print. */
        override fun identical(a: Photo, b: Photo, stopped: () -> Boolean) =
            if (unreadable) null else prints[String(a.path)] === prints[String(b.path)]
    }

    fun run(items: List<Item>, stopped: () -> Boolean = { false }): Boolean {
        val scan = PhotoScan(memo, cache, sight, Gate(), stopped)
        val done = scan.run(items, again = false, asTheyCome = false) { found ->
            told++
            sets = found.map { "${it.set} ${String(it.path)}" }
        }
        compared = scan.compared
        return done
    }
}
