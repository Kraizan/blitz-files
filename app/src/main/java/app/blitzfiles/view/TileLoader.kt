package app.blitzfiles.view

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Process
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Work
import java.util.concurrent.Executors

/** The most tiles held, about a megabyte each. */
private const val MOST_TILES = 48
private const val PRIORITY_DROP = 2

/**
 * The sharp squares of the one photo zoomed into, decoded on a thread of their own, the nearest
 * the middle first. BitmapRegionDecoder is only ever used from that thread.
 */
class TileLoader(private val arrived: () -> Unit) {
    private val thread = lazy {
        Executors.newSingleThreadExecutor {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + PRIORITY_DROP)
                it.run()
            }, "blitz-tiles")
        }
    }
    private var path: String? = null
    private var orientation: Orientation? = null
    private val turn = Matrix()
    /** Only on the tile thread. */
    private var decoder: BitmapRegionDecoder? = null
    private var decoderPath: String? = null

    private val cache = LinkedHashMap<Tile, Bitmap>(MOST_TILES, 0.75f, true)
    private val visible = ArrayList<Tile>()
    /** What a damaged file can't give: not asked for again. */
    private val failed = HashSet<Tile>()
    private var loading: Tile? = null
    private val times = ArrayList<Long>()

    private val matrix = Matrix()
    private val raw = IntArray(4)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    val bytes get() = cache.values.sumOf { it.allocationByteCount }

    /** What [page], drawn at [box] in the view, needs. */
    fun show(page: Page, box: Box, viewWidth: Float, viewHeight: Float) {
        if (path != page.path) open(page)
        val oriented = orientation ?: return
        visibleTiles(oriented.width, oriented.height, box, viewWidth, viewHeight, MOST_TILES, visible)
        next()
    }

    private fun open(page: Page) {
        clear()
        path = page.path
        val target = page.path
        thread.value.execute {
            val made = try {
                if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(target)
                else @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(target, false)
            } catch (e: Exception) {
                null
            }
            decoder?.recycle()
            decoder = made
            decoderPath = target
            if (made == null) return@execute
            val oriented = Orientation(page.turned, made.width, made.height)
            Work.main.post {
                // A decoder that already turns the pixels would be turned twice: no tiles then.
                if (path != target || oriented.width != page.width) return@post
                orientation = oriented
                val m = oriented.matrix()
                turn.setValues(floatArrayOf(m[0], m[1], m[2], m[3], m[4], m[5], 0f, 0f, 1f))
                arrived()
            }
        }
    }

    private fun next() {
        if (loading != null) return
        val tile = visible.firstOrNull { it !in cache && it !in failed }
        if (tile == null) {
            report()
            return
        }
        val oriented = orientation ?: return
        val target = path ?: return
        loading = tile
        val where = IntArray(4)
        oriented.toRaw(tile.left, tile.top, minOf(tile.left + tile.span, oriented.width),
            minOf(tile.top + tile.span, oriented.height), where)
        thread.value.execute {
            val start = Perf.now()
            val bitmap = if (decoderPath != target) null else try {
                decoder?.decodeRegion(Rect(where[0], where[1], where[2], where[3]),
                    BitmapFactory.Options().apply {
                        inSampleSize = tile.sample
                        inPreferredConfig = Bitmap.Config.HARDWARE
                    })
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
            val took = Perf.now() - start
            Work.main.post {
                loading = null
                if (path == target && bitmap == null) failed.add(tile)
                if (path == target && bitmap != null) {
                    times.add(took)
                    cache[tile] = bitmap
                    while (cache.size > MOST_TILES) cache.remove(cache.keys.first())
                    arrived()
                }
                // Also after a change of photo: the new one's tiles are waiting for this thread.
                next()
            }
        }
    }

    private fun report() {
        if (times.isEmpty()) return
        times.sort()
        Perf.log("viewerTiles count=${times.size} median=${Perf.ms(0, times[times.size / 2])}")
        times.clear()
    }

    /** Over the screen-size picture, which [box] places. No allocation. */
    fun draw(canvas: Canvas, box: Box, forPath: String) {
        val oriented = orientation ?: return
        if (path != forPath) return
        val scale = box.width / oriented.width
        for (i in visible.indices) {
            val tile = visible[i]
            val bitmap = cache[tile] ?: continue
            oriented.toRaw(tile.left, tile.top, minOf(tile.left + tile.span, oriented.width),
                minOf(tile.top + tile.span, oriented.height), raw)
            matrix.setScale((raw[2] - raw[0]).toFloat() / bitmap.width,
                (raw[3] - raw[1]).toFloat() / bitmap.height)
            matrix.postTranslate(raw[0].toFloat(), raw[1].toFloat())
            matrix.postConcat(turn)
            matrix.postScale(scale, scale)
            matrix.postTranslate(box.left, box.top)
            canvas.drawBitmap(bitmap, matrix, paint)
        }
    }

    fun clear() {
        path = null
        orientation = null
        visible.clear()
        failed.clear()
        cache.clear()
    }

    fun stop() {
        clear()
        if (!thread.isInitialized()) return
        thread.value.execute {
            decoder?.recycle()
            decoder = null
        }
        thread.value.shutdown()
    }
}
