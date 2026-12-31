package app.blitzfiles.volumes

import app.blitzfiles.NativeVolumes
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Priority
import app.blitzfiles.core.Turns
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A search index of each card and drive, with a cache of its own by the volume's UUID. Loaded
 * from the cache at once and then walked again, apart from internal storage's index.
 */
object VolumeIndex {
    /** Told on the main thread when results may differ. */
    var onChange: (() -> Unit)? = null

    private val waiting = AtomicBoolean()
    /** Volumes whose cache has been loaded. Only [Work.volumes] uses it. */
    private val opened = HashSet<String>()

    /** Brings every index up to date. Costs nothing without a card or drive. */
    fun refresh() {
        val app = Volumes.app ?: return
        if (Volumes.list.isEmpty() || !waiting.compareAndSet(false, true)) return
        Work.volumes.execute {
            waiting.set(false)
            val volumes = Volumes.list
            opened.retainAll(volumes.map { it.path }.toSet())
            for (volume in volumes) {
                val cache = File(app.cacheDir, "index-${volume.uuid}.bin").absolutePath.toByteArray()
                if (opened.add(volume.path) && NativeVolumes.indexOpen(cache, volume.root) > 0) changed()
                val start = Perf.now()
                val count = Turns.take(Priority.REFRESH) {
                    NativeVolumes.indexRefresh(cache, volume.root)
                } ?: continue
                Perf.log("volumeIndexRefresh ms=${Perf.ms(start)} count=$count")
                if (count >= 0) changed()
            }
        }
    }

    private fun changed() {
        Work.main.post { onChange?.invoke() }
    }
}
