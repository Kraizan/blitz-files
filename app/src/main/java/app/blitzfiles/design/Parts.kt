package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.ColorRes
import app.blitzfiles.R
import kotlin.math.ceil

/** The lean of the top of a button that stands in a stack, dp. */
private const val STACKED_CUT = 16

/** How a part is filled. */
enum class Fill(@param:ColorRes @get:ColorRes val fill: Int, @param:ColorRes @get:ColorRes val ink: Int) {
    QUIET(R.color.well, R.color.ink),
    FILLED(R.color.fill_on, R.color.on_fill_on),
    DANGER(R.color.danger, R.color.on_danger),
}

fun Context.spPx(value: Float) =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

/**
 * A button, or one choice of several ([choice] says whether it is the chosen one). The label is
 * placed by the width it has in bold, so that choosing it moves nothing.
 */
@SuppressLint("ViewConstructor")
class PartView(
    context: Context,
    private var label: String,
    private val fill: Fill,
    private val choice: Boolean?,
    sp: Float,
    onClick: () -> Unit,
) : View(context) {
    private val bold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.spPx(sp)
        typeface = Typeface.DEFAULT_BOLD
        color = context.getColor(fill.ink)
    }
    private val paint = if (choice != false) bold
        else TextPaint(bold).apply { typeface = Style.MEDIUM }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(fill.fill) }
    private val press = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.press) }
    private val shape = Path()

    /** Which part of how many, or 0 of 1 in a stack. */
    var at = 0
    var count = 1
    var stacked = false

    /** The label's width, whether chosen or not: the wider of its two faces. */
    private val wide get() = maxOf(bold.measureText(label), paint.measureText(label))
    private val size = bold.textSize

    /** What the label needs on one line: it is never broken. */
    val needed get() = ceil(wide * size / bold.textSize).toInt() + context.dp(Space.TIGHT)

    /** Says something else, in the same place. */
    fun relabel(next: String) {
        if (next == label) return
        label = next
        contentDescription = next
        requestLayout()
        invalidate()
    }

    init {
        contentDescription = label
        isClickable = true
        isFocusable = true
        isSelected = choice == true
        setOnClickListener { onClick() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        // Wider than a whole row, at the largest text, it is set smaller instead.
        bold.textSize = size
        paint.textSize = size
        val room = width - context.dp(Space.SMALL)
        if (wide > room && room > 0) {
            val fitted = size * room / wide
            bold.textSize = fitted
            paint.textSize = fitted
        }
        val tall = ceil(paint.fontSpacing).toInt() + context.dp(Space.MID)
        val least = context.dp(if (stacked) Frame.PART_STACKED else Frame.PART)
        setMeasuredDimension(width, maxOf(least, tall,
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
                MeasureSpec.getSize(heightMeasureSpec) else 0))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val x = if (stacked) floatArrayOf(context.dp(STACKED_CUT).toFloat(), w, w, 0f)
            else Frame.partShape(at, count, w, h, context.dp(Frame.PART_GAP).toFloat())
        shape.rewind()
        shape.moveTo(x[0], 0f)
        shape.lineTo(x[1], 0f)
        shape.lineTo(x[2], h)
        shape.lineTo(x[3], h)
        shape.close()
        canvas.drawPath(shape, shapePaint)
        if (isPressed || isFocused) canvas.drawPath(shape, press)
        // Placed by its bold width, so that choosing it moves nothing.
        canvas.drawText(label, (w - bold.measureText(label)) / 2,
            (h - paint.ascent() - paint.descent()) / 2, paint)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className =
            if (choice == null) "android.widget.Button" else "android.widget.RadioButton"
        info.isSelected = choice == true
    }
}

/** Equal parts side by side, or one under another if a label would not fit in its share. */
class PartsRow(context: Context) : ViewGroup(context) {
    private var stacked = false

    init {
        clipChildren = false
    }

    private fun part(i: Int) = getChildAt(i) as PartView

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val n = childCount
        stacked = (0 until n).any { part(it).needed > width / n } ||
            resources.configuration.fontScale >= 1.8f
        var height = 0
        for (i in 0 until n) {
            val child = part(i)
            child.stacked = stacked
            child.at = if (layoutDirection == LAYOUT_DIRECTION_RTL) n - 1 - i else i
            child.count = n
            val wide = if (stacked) width else width * (i + 1) / n - width * i / n
            child.measure(MeasureSpec.makeMeasureSpec(wide, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            height = if (stacked) height + child.measuredHeight
                else maxOf(height, child.measuredHeight)
        }
        if (stacked) {
            height += context.dp(Frame.STACK_GAP) * (n - 1)
        } else {
            for (i in 0 until n) {
                part(i).measure(MeasureSpec.makeMeasureSpec(part(i).measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            }
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        var y = 0
        for (i in 0 until childCount) {
            val child = part(i)
            var x = if (stacked) 0 else width * i / childCount
            if (layoutDirection == LAYOUT_DIRECTION_RTL && !stacked) x = width - x - child.measuredWidth
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            if (stacked) y += child.measuredHeight + context.dp(Frame.STACK_GAP)
        }
    }
}
