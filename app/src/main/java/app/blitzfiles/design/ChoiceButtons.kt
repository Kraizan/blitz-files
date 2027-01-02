package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.ColorRes
import app.blitzfiles.R
import kotlin.math.ceil

/** How a button, or one choice of several, is filled. */
enum class Fill(@param:ColorRes @get:ColorRes val fill: Int, @param:ColorRes @get:ColorRes val ink: Int) {
    QUIET(R.color.surface_high, R.color.accent),
    /** A choice that is not the chosen one. */
    CHOICE(R.color.surface_high, R.color.ink),
    FILLED(R.color.accent, R.color.on_accent),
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
    style: TextStyle,
    onClick: () -> Unit,
) : View(context) {
    private val bold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.spPx(style.sp)
        typeface = Style.SEMIBOLD
        color = context.getColor(fill.ink)
    }
    private val paint = if (choice != false) bold
        else TextPaint(bold).apply { typeface = Style.MEDIUM }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(fill.fill) }
    private val press = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.press) }

    /** One of a stack of buttons, which are each higher. */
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
        // A pill, whatever its height.
        val round = h / 2
        canvas.drawRoundRect(0f, 0f, w, h, round, round, shapePaint)
        if (isPressed || isFocused) canvas.drawRoundRect(0f, 0f, w, h, round, round, press)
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
    private val gap = context.dp(Space.SMALL)

    private fun part(i: Int) = getChildAt(i) as PartView

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val n = childCount
        val share = (width - gap * (n - 1)) / maxOf(1, n)
        stacked = (0 until n).any { part(it).needed > share } ||
            resources.configuration.fontScale >= 1.8f
        var height = 0
        for (i in 0 until n) {
            val child = part(i)
            child.stacked = stacked
            val wide = if (stacked) width else share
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
            var x = if (stacked) 0 else i * (child.measuredWidth + gap)
            if (layoutDirection == LAYOUT_DIRECTION_RTL && !stacked) x = width - x - child.measuredWidth
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            if (stacked) y += child.measuredHeight + context.dp(Frame.STACK_GAP)
        }
    }
}
