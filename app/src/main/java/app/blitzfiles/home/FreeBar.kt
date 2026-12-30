package app.blitzfiles.home

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.format.Formatter
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.design.TextInk
import app.blitzfiles.design.Tone
import app.blitzfiles.design.pressShape
import kotlin.math.ceil

/** Under this share of free space the bar turns to the danger colour and says so. */
private const val ALMOST_FULL = 0.05

/**
 * The free space, directly over the map: one slanted, outlined piece the screen's width, with
 * what is free at its left and the total at its right end. Where the map is [folded] away, the
 * same words with a thin strip of the map's colours under them. Pressing it opens "Free up
 * space"; TalkBack reads one sentence. Its height depends on the font size only, so new numbers never
 * move anything.
 */
@SuppressLint("ViewConstructor")
class FreeBar(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val ink = TextInk(context)
    private fun paint(@ColorRes color: Int) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = context.getColor(color) }

    private val fill = paint(R.color.free_fill)
    private val outline = paint(R.color.free_outline).apply {
        style = Paint.Style.STROKE
        strokeWidth = BAR_STROKE * density
    }
    private val strips = Array(StorageMap.TYPES) { paint(Tone.of(MAP_KINDS[it]).fill) }
    private val path = Path()
    private val corners = FloatArray(StorageMap.POINTS)

    private var data: HomeData? = null
    private var free = ""
    private var total = ""
    private var almost = ""
    private val low get() = almost.isNotEmpty()

    var folded = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
        // Seen only while pressed: the bar's own shape, or folded away its whole box.
        foreground = context.pressShape { w, h ->
            if (folded) {
                addRect(0f, 0f, w, h, Path.Direction.CW)
            } else {
                val points = FloatArray(StorageMap.POINTS)
                barOutline(w / density, h / density, points)
                StorageMap.trace(points, { x, y -> moveTo(x * density, y * density) },
                    { x, y -> lineTo(x * density, y * density) })
                close()
            }
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.free_up_space)))
    }

    fun show(next: HomeData) {
        data = next
        val left = Formatter.formatShortFileSize(context, next.free)
        val all = Formatter.formatShortFileSize(context, next.total)
        val low = next.total > 0 && next.free < next.total * ALMOST_FULL
        free = context.getString(R.string.free_figure, left)
        total = context.getString(R.string.of_total, all)
        almost = if (low) context.getString(R.string.almost_full) else ""
        fill.color = context.getColor(if (low) R.color.free_low_fill else R.color.free_fill)
        outline.color =
            context.getColor(if (low) R.color.free_low_outline else R.color.free_outline)
        contentDescription = context.getString(R.string.free_sentence, left, all) +
            if (low) " $almost" else ""
        // A long folded line may wrap differently.
        if (folded) requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val tall = if (folded) {
            foldedWords(width / density, free, total, almost, ink).height
        } else {
            barHeight(ink)
        }
        setMeasuredDimension(width, ceil(tall * density).toInt())
    }

    private fun trace(points: FloatArray) {
        path.rewind()
        StorageMap.trace(points, { x, y -> path.moveTo(x * density, y * density) },
            { x, y -> path.lineTo(x * density, y * density) })
        path.close()
    }

    /** On the bar, or folded away, on the ground. */
    private fun color(type: Type) = context.getColor(when (type) {
        Type.FREE_ALMOST ->
            if (folded) R.color.danger else R.color.free_low_text
        Type.FREE_TOTAL -> if (folded) R.color.ink_soft
            else if (low) R.color.free_low_total else R.color.free_total
        else -> if (folded) { if (low) R.color.danger else R.color.ink }
            else if (low) R.color.free_low_text else R.color.free_text
    })

    override fun onDraw(canvas: Canvas) {
        val now = data ?: return
        val wide = width / density
        val words = if (folded) {
            val lines = foldedWords(wide, free, total, almost, ink)
            if (now.counted) {
                for ((type, points) in stripOutlines(MapModel.bytes(now), wide, lines.stripTop)) {
                    trace(points)
                    canvas.drawPath(path, strips[type])
                }
            }
            lines.words
        } else {
            barOutline(wide, height / density, corners)
            trace(corners)
            canvas.drawPath(path, fill)
            canvas.drawPath(path, outline)
            barWords(wide, height / density, free, total, almost, ink)
        }
        for (word in words) ink.draw(canvas, word, color(word.type))
    }
}
