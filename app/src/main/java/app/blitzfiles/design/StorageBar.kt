package app.blitzfiles.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_SHEET
import app.blitzfiles.core.ICON_VIDEO

/** The view's height, and where the bar and the free space lie in it, dp. */
private const val HIGH = 28
private const val BAR_TOP = 7f
private const val BAR_FOOT = 21f
private const val FREE_TOP = 8f
private const val FREE_HIGH = 12f
private const val FREE_ROUND = 6f
/** The room between what is used and what is free, which the arc crosses. */
private const val GAP = 24f
/** The bar's corners, outer and inner, what parts two segments, and the least of one. */
private const val OUTER = 7f
private const val INNER = 3f
private const val APART = 2f
private const val LEAST = 8f
private const val DOT_RADIUS = 2.5f
private const val SPARK_STROKE = 1.5f
private const val GLOW_STROKE = 5f
/** The arc across [GAP]: how far along, and how far down. */
private val ARC = floatArrayOf(0f, 14f, 6f, 9f, 9f, 16f, 14f, 11f, 17f, 19f, GAP - 1f, 14f)

/** The colour of a kind of file, as in the storage bar and its legend. */
@ColorRes
fun kindColor(kind: Int) = when (kind) {
    ICON_VIDEO -> R.color.storage_video
    ICON_IMAGE -> R.color.storage_image
    ICON_AUDIO -> R.color.storage_audio
    ICON_APK -> R.color.storage_apps
    ICON_DOCUMENT, ICON_PDF, ICON_SHEET -> R.color.storage_document
    else -> R.color.storage_other
}

/**
 * What the storage holds, as one bar by kind with a short electric arc before what is free.
 * With nothing to show it is the free slab's outline, at the same size.
 */
class StorageBar(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val fills = ArrayList<Paint>()
    private var parts = LongArray(0)
    private var total = 0L

    private val slab = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.surface_high)
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.outline)
        style = Paint.Style.STROKE
        strokeWidth = SPARK_STROKE * density
    }
    private val spark = stroke(R.color.accent, SPARK_STROKE)
    private val glow = stroke(R.color.glow, GLOW_STROKE)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent) }

    private val arc = Path()
    private val outline = Path()
    private val segments = ArrayList<Path>()
    private val free = RectF()
    private var from = 0f
    private var to = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    private fun stroke(@ColorRes color: Int, wide: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = context.getColor(color)
        style = Paint.Style.STROKE
        strokeWidth = wide * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    /** [sizes] in bytes, each in its colour, of a storage of [all] bytes. */
    fun show(sizes: LongArray, colors: IntArray, all: Long) {
        parts = sizes
        total = all
        fills.clear()
        for (color in colors) {
            fills.add(Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = context.getColor(color) })
        }
        trace()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(HIGH))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = trace()

    private fun trace() {
        segments.clear()
        arc.rewind()
        val wide = width.toFloat()
        if (wide <= 0) return
        val used = parts.sum()
        val share = if (total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else 0f
        val end = (wide - GAP * density) * share
        val shown = parts.indices.filter { parts[it] > 0 }
        if (end > 0 && shown.isNotEmpty()) {
            val room = end - APART * density * (shown.size - 1)
            val want = shown.map { maxOf(LEAST * density, room * parts[it] / used) }
            val scale = room / want.sum()
            var x = 0f
            val at = arrayOfNulls<Path>(parts.size)
            shown.forEachIndexed { i, part ->
                val next = x + want[i] * scale
                at[part] = Path().apply {
                    addRect(x, BAR_TOP * density, next, BAR_FOOT * density, Path.Direction.CW)
                }
                x = next + APART * density
            }
            for (path in at) segments.add(path ?: Path())
        }
        val radii = floatArrayOf(OUTER, OUTER, INNER, INNER, INNER, INNER, OUTER, OUTER)
        for (i in radii.indices) radii[i] *= density
        outline.rewind()
        outline.addRoundRect(0f, BAR_TOP * density, end, BAR_FOOT * density, radii,
            Path.Direction.CW)
        from = if (end > 0) end + density else 0f
        to = if (end > 0) end + GAP * density else 0f
        free.set(to, FREE_TOP * density - density / 4, wide - edge.strokeWidth / 2,
            (FREE_TOP + FREE_HIGH) * density)
        if (end <= 0) return
        arc.moveTo(from, ARC[1] * density)
        for (i in 2 until ARC.size step 2) arc.lineTo(from + ARC[i] * density, ARC[i + 1] * density)
    }

    override fun onDraw(canvas: Canvas) {
        val round = FREE_ROUND * density
        canvas.drawRoundRect(free, round, round, slab)
        canvas.drawRoundRect(free, round, round, edge)
        if (segments.isEmpty()) return
        canvas.save()
        canvas.clipPath(outline)
        for (i in segments.indices) canvas.drawPath(segments[i], fills[i])
        canvas.restore()
        canvas.drawPath(arc, glow)
        canvas.drawPath(arc, spark)
        canvas.drawCircle(from, ARC[1] * density, DOT_RADIUS * density, dot)
        canvas.drawCircle(from + ARC[ARC.size - 2] * density, ARC[1] * density,
            DOT_RADIUS * density, dot)
    }
}
