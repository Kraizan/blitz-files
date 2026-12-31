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
private fun Context.chipText() = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = spPx(Style.SMALL)
    typeface = Style.MEDIUM
    color = getColor(R.color.ink)
}

private fun Context.chipHigh(text: TextPaint) =
    maxOf(dp(Space.TOUCH), ceil(text.fontSpacing).toInt() + dp(Space.MID))

/** How high a [CutChip] is, whatever it says. */
fun Context.cutChipHeight() = chipHigh(chipText())

/**
 * An icon and a name on a tile with its corner cut, as in home's rows. [name] has its middle
 * left out past [longest] dp; [after] is said in full behind it, such as a count.
 */
@SuppressLint("ViewConstructor")
open class CutChip(
    context: Context, name: String, after: String, longest: Int,
    private val held: String,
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
        rewind()
        moveTo(0f, 0f)
        lineTo(wide - cut, 0f)
        lineTo(wide, minOf(context.dp(Style.CORNER_HIGH).toFloat(), tall))
        lineTo(wide, tall)
        lineTo(0f, tall)
        close()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(
        context.dp(Space.MID * 2 + ICON + Space.SMALL) + ceil(text.measureText(shown)).toInt(),
        context.cutChipHeight())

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
