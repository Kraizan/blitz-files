package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextPaint
import android.text.TextUtils
import android.view.accessibility.AccessibilityNodeInfo
import app.blitzfiles.R
import kotlin.math.ceil

private const val ICON = 20
/** How high a low chip's tile is at least, dp; what is pressed stays [Space.TOUCH]. */
private const val LOW_TILE = 36

private fun Context.chipText() = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = spPx(Style.SMALL)
    typeface = Style.MEDIUM
    color = getColor(R.color.ink)
}

private fun Context.chipHigh(text: TextPaint) =
    maxOf(dp(Space.TOUCH), ceil(text.fontSpacing).toInt() + dp(Space.MID))

private fun Context.tileHigh(text: TextPaint, low: Boolean) =
    if (low) maxOf(dp(LOW_TILE), ceil(text.fontSpacing).toInt() + dp(Space.SMALL))
    else chipHigh(text)

/** How high a [CutChip] is, whatever it says. */
fun Context.cutChipHeight(low: Boolean = false) =
    maxOf(dp(Space.TOUCH), tileHigh(chipText(), low))

/** How far what is pressed of a low chip reaches over and under its tile. */
fun Context.cutChipInset() = (cutChipHeight(low = true) - tileHigh(chipText(), true)) / 2

/**
 * An icon and a name on a tile with its corner cut, as in home's rows. [name] has its middle
 * left out past [longest] dp; [after] is said in full behind it, such as a count.
 */
@SuppressLint("ViewConstructor")
open class CutChip(
    context: Context, name: String, after: String, longest: Int,
    private val held: String,
    /** A tile lower than what is pressed. */
    private val low: Boolean = false,
    /** Draws the icon in the box of [side] at [left], [top]. */
    private val icon: (canvas: Canvas, left: Int, top: Int, side: Int) -> Unit,
) : TapView(context) {
    private val text = context.chipText()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.tile) }
    private val shape = Path()
    private val shown = TextUtils.ellipsize(
        name, text, context.dp(longest).toFloat(), TextUtils.TruncateAt.MIDDLE).toString() + after

    init {
        isLongClickable = true
        foreground = context.pressShape { w, h -> cornered(w, h) }
    }

    private fun Path.cornered(wide: Float, tall: Float) {
        val cut = context.dp(Style.CORNER).toFloat()
        val over = if (low) context.cutChipInset().toFloat() else 0f
        rewind()
        moveTo(0f, over)
        lineTo(wide - cut, over)
        lineTo(wide, minOf(over + context.dp(Style.CORNER_HIGH), tall - over))
        lineTo(wide, tall - over)
        lineTo(0f, tall - over)
        close()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(
        context.dp(Space.MID * 2 + ICON + Space.SMALL) + ceil(text.measureText(shown)).toInt(),
        context.cutChipHeight(low))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) =
        shape.cornered(w.toFloat(), h.toFloat())

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, fill)
        val side = context.dp(ICON)
        val left = context.dp(Space.MID)
        icon(canvas, left, (height - side) / 2, side)
        canvas.drawText(shown, (left + side + context.dp(Space.SMALL)).toFloat(),
            height / 2f - (text.ascent() + text.descent()) / 2, text)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.open)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_LONG_CLICK, held))
    }
}
