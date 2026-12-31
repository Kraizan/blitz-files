package app.blitzfiles.home

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.format.Formatter
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.Work
import app.blitzfiles.design.Motion
import app.blitzfiles.design.TextInk
import app.blitzfiles.design.Tone
import java.util.concurrent.FutureTask

/** The areas, in the order the layout numbers them. */
const val AREA_VIDEO = 0
const val AREA_IMAGE = 1
/** Apps and system: what no file accounts for. */
const val AREA_SYSTEM = 2
/** Other files: those of none of the four media types. */
const val AREA_OTHER = 3
const val AREA_AUDIO = 4
const val AREA_DOCUMENT = 5

val MAP_KINDS = intArrayOf(
    ICON_VIDEO, ICON_IMAGE, ICON_FILE, ICON_APK, ICON_AUDIO, ICON_DOCUMENT)
private val NAMES = intArrayOf(R.string.videos, R.string.images, R.string.apps_system, R.string.other_files,
    R.string.audio, R.string.documents)
/** Where each area's bytes and count are in [HomeData], or -1. */
private val SIZE_AT = intArrayOf(1, 0, -1, 4, 2, 3)
private val COUNT_AT = intArrayOf(1, 0, -1, 8, 4, 2)

/** The map's words for one set of numbers, which no size changes. Any thread. */
class MapText(context: Context, val data: HomeData?) {
    private val ink = TextInk(context)
    val bytes = MapModel.bytes(data)
    val names = Array(StorageMap.TYPES) { context.getString(NAMES[it]) }
    val growth = MapModel.growth(ink)
    val sizes = Array(StorageMap.TYPES) {
        if (data?.counted != true) "" else Formatter.formatShortFileSize(context, bytes[it])
    }
    /** Measured here, so that the first frame only lays the map out. */
    val widths = nameWidths(names, sizes, ink)
    /** How the map was last laid out. */
    var last = MapMemory.parse(Prefs.mapLayout(context))
    val counts = Array(StorageMap.TYPES) { i ->
        if (data?.counted != true || COUNT_AT[i] < 0) null else {
            val count = data.counts[COUNT_AT[i]]
            context.resources.getQuantityString(R.plurals.files, count, count)
        }
    }
}

/** Everything the map draws: the words, and the layout for one size. */
class MapModel private constructor(
    val text: MapText, val width: Int, val height: Int, val map: StorageMap,
) {
    val data get() = text.data
    /** Without counts the map is one plain area. */
    val counted get() = data?.counted == true
    val names get() = text.names
    val sizes get() = text.sizes
    val counts get() = text.counts

    companion object {
        /** The map's height on a phone with room for it, dp. */
        const val HEIGHT = 144

        /** The words' height at text size 1, dp. */
        private const val LOW = 34f

        /** What large text adds to a row of the map, dp. */
        fun growth(ink: TextInk) = lowRow(ink) - LOW

        /** The bytes of each area: apps and system are what all the files leave of the used space. */
        fun bytes(data: HomeData?): LongArray {
            val out = LongArray(StorageMap.TYPES)
            if (data == null) return out
            var known = 0L
            for (i in out.indices) {
                if (SIZE_AT[i] < 0) continue
                out[i] = data.sizes[SIZE_AT[i]]
                known += out[i]
            }
            out[AREA_SYSTEM] = maxOf(0L, data.total - data.free - known)
            return out
        }

        /** [width] and [height] are in pixels. Only arithmetic: well under a millisecond. */
        fun make(context: Context, text: MapText, width: Int, height: Int): MapModel {
            val start = Perf.now()
            val density = context.resources.displayMetrics.density
            val map = StorageMap.solve(text.bytes, width / density, height / density,
                names = text.widths, last = text.last)
            // Only a map of counted types says anything about the next one.
            if (text.data?.counted == true && map.memory.toString() != text.last?.toString()) {
                text.last = map.memory
                Prefs.setMapLayout(context, map.memory.toString())
            }
            if (layoutMs.isEmpty()) layoutMs = Perf.ms(start)
            return MapModel(text, width, height, map)
        }

        private var first: FutureTask<MapText>? = null

        /** How long the first map's words, layout and paths took. */
        var textMs = ""
            private set
        private var layoutMs = ""
        var pathsMs = ""

        /** How long the first frame stood waiting for the words. */
        private var waitMs = ""

        fun timing() = "text=$textMs textWait=$waitMs layout=$layoutMs paths=$pathsMs"

        private fun words(context: Context, data: HomeData?): MapText {
            val start = Perf.now()
            return MapText(context, data).also { if (textMs.isEmpty()) textMs = Perf.ms(start) }
        }

        /** Gets the first frame's words ready while the activity makes its views. */
        fun preload(context: Context, data: () -> HomeData?) {
            val app = context.applicationContext
            first = FutureTask { words(app, data()) }.also { Thread(it, "blitz-map").start() }
        }

        /** The preloaded words, if they are of [data], or else made now. */
        fun textOf(context: Context, data: HomeData?): MapText {
            val task = first
            first = null
            val start = Perf.now()
            return (task?.get()?.takeIf { it.data === data } ?: words(context, data))
                .also { if (waitMs.isEmpty()) waitMs = Perf.ms(start) }
        }
    }
}

/**
 * The storage map, drawn whole. Each area is also an item of its own for TalkBack: an empty child
 * over its middle, which touches pass through, so that only the drawn shape takes them.
 */
@SuppressLint("ViewConstructor")
class MapView(
    context: Context,
    private val onOpen: (area: Int) -> Unit,
    private val onPress: (area: Int) -> Unit,
    private val onAbort: () -> Unit,
) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private var data: HomeData? = null
    private var model: MapModel? = null
    /** New numbers that came while a finger was down. */
    private var waiting: MapModel? = null
    private var requested = 0

    private val paths = Array(StorageMap.TYPES) { Path() }
    private val fills = Array(StorageMap.TYPES) { paint(Tone.of(MAP_KINDS[it]).fill) }
    private val inks = IntArray(StorageMap.TYPES) { context.getColor(Tone.of(MAP_KINDS[it]).on) }
    private val gap = paint(R.color.background).apply {
        style = Paint.Style.STROKE
        strokeWidth = MAP_GAP * density
    }
    private val pressedPaint = paint(R.color.press)
    private val plain = paint(R.color.tile)
    private val ink = TextInk(context)
    private val cut = FloatArray(4)
    private var pressed = -1

    private fun paint(@ColorRes color: Int) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = context.getColor(color) }

    init {
        setWillNotDraw(false)
        repeat(StorageMap.TYPES) { area ->
            addView(object : View(context) {
                override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
            }.apply {
                setOnClickListener { onOpen(area) }
                // Touches are the map's to sort out; TalkBack still clicks.
                isClickable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
                id = generateViewId()
            })
        }
    }

    fun show(next: HomeData?) {
        if (model != null && next === data) return
        data = next
        val now = model ?: return
        val asked = ++requested
        Work.home.execute {
            val text = MapText(context, next)
            Work.main.post {
                if (asked == requested) {
                    apply(MapModel.make(context, text, now.width, now.height))
                }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (model?.width != width || model?.height != height) {
            // For the first frame: what was worked out while starting, or here and now.
            requested++
            // A new size keeps the words, and only lays them out again.
            val text = model?.text?.takeIf { it.data === data } ?: MapModel.textOf(context, data)
            apply(MapModel.make(context, text, width, height))
        }
        setMeasuredDimension(width, height)
        place()
    }

    private fun apply(next: MapModel) {
        if (Motion.isHeld && model?.width == next.width && model?.height == next.height) {
            waiting = next
            return
        }
        waiting = null
        val old = model
        model = next
        build()
        describe(next)
        if (old != null) place()
        invalidate()
    }

    private fun describe(next: MapModel) {
        for ((at, area) in next.map.order.withIndex()) {
            val child = getChildAt(area)
            child.contentDescription = when {
                !next.counted -> next.names[area]
                next.counts[area] == null -> resources.getString(
                    R.string.area_size, next.names[area], next.sizes[area])
                else -> resources.getString(R.string.area_files,
                    next.names[area], next.sizes[area], next.counts[area])
            }
            child.accessibilityTraversalAfter =
                if (at == 0) NO_ID else getChildAt(next.map.order[at - 1]).id
        }
    }

    private fun build() {
        val start = Perf.now()
        val cells = model?.map?.cells ?: return
        for (i in paths.indices) {
            val path = paths[i]
            path.rewind()
            StorageMap.trace(cells[i], { x, y -> path.moveTo(x * density, y * density) },
                { x, y -> path.lineTo(x * density, y * density) })
            path.close()
        }
        if (MapModel.pathsMs.isEmpty()) MapModel.pathsMs = Perf.ms(start)
    }

    /** Each item covers the box that is surely inside its area. */
    private fun place() {
        val map = model?.map ?: return
        for (i in 0 until StorageMap.TYPES) {
            val p = map.cells[i]
            val child = getChildAt(i)
            val left = (maxOf(p[0], p[6]) * density).toInt()
            val right = (minOf(p[2], p[4]) * density).toInt()
            val top = (p[1] * density).toInt()
            val bottom = (p[5] * density).toInt()
            child.measure(MeasureSpec.makeMeasureSpec(maxOf(0, right - left), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY))
            child.layout(left, top, maxOf(left, right), bottom)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

    private fun area(event: MotionEvent) =
        model?.takeIf { it.counted }?.map?.hit(event.x / density, event.y / density) ?: -1

    override fun onInterceptTouchEvent(event: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = area(event)
                if (pressed < 0) return false
                onPress(pressed)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (pressed >= 0 && area(event) != pressed) release()
            MotionEvent.ACTION_UP -> {
                val on = pressed
                if (on >= 0) {
                    pressed = -1
                    invalidate()
                    playSoundEffect(android.view.SoundEffectConstants.CLICK)
                    onOpen(on)
                }
                lifted()
            }
            MotionEvent.ACTION_CANCEL -> {
                release()
                lifted()
            }
        }
        return true
    }

    private fun release() {
        if (pressed < 0) return
        pressed = -1
        invalidate()
        onAbort()
    }

    private fun lifted() {
        val next = waiting ?: return
        post { if (waiting === next) apply(next) }
    }

    override fun onDraw(canvas: Canvas) {
        val now = model ?: return
        if (!now.counted) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), plain)
            return
        }
        for (i in paths.indices) canvas.drawPath(paths[i], fills[i])
        words(canvas, now)
        if (pressed >= 0) canvas.drawPath(paths[pressed], pressedPaint)
        // The gaps last, over the words too. The screen's edges have none.
        for (i in paths.indices) {
            StorageMap.gaps(now.map.cells, i, now.map.width, cut) {
                canvas.drawLine(it[0] * density, it[1] * density, it[2] * density,
                    it[3] * density, gap)
            }
        }
    }

    private fun words(canvas: Canvas, now: MapModel) {
        allMapWords(now.map.cells, now.map.width, now.map.height, now.names, now.sizes, ink)
            .forEachIndexed { i, words -> words.forEach { ink.draw(canvas, it, inks[i]) } }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.view.ViewGroup"
    }
}
