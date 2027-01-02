package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.text.Layout
import android.text.StaticLayout
import android.view.ViewGroup
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import app.blitzfiles.R
import kotlin.math.ceil

/** The least height of one action, dp. */
private const val ACTION_HIGH = 60

/** One of a bar's actions: an icon over its name. The name is left out where it can't fit. */
@SuppressLint("ViewConstructor")
class ActionButton(
    context: Context, @DrawableRes iconId: Int, private val label: String,
    /** Of the label, and of the icon: the viewer's bars are dark in both themes. */
    @ColorRes tint: Int = R.color.ink,
    @ColorRes iconTint: Int = R.color.accent,
    onClick: () -> Unit,
) : TapView(context) {
    private val icon = context.icon(iconId, iconTint)
    private val paint = context.textPaint(TextStyle.ACTION, tint)
    private val iconSize = context.dp(Style.ICON)
    private val gap = context.dp(Space.TIGHT)

    /** Looks unavailable but still taps, to say why. */
    var dimmed = false
        set(value) {
            field = value
            alpha = if (value) Style.DIMMED else 1f
        }

    /** Off for every button of a row or for none; [ActionRow] decides. */
    var labelled = true

    /** The narrowest width that breaks no word of the label. */
    val labelWidth get() = ceil(label.split(' ').maxOf(paint::measureText)).toInt() + gap * 2

    private var lines: StaticLayout? = null

    init {
        contentDescription = label
        setOnClickListener { onClick() }
        foreground = context.pressRounded(Radius.BAR)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        lines = if (!labelled) null else StaticLayout.Builder
            .obtain(label, 0, label.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
        val needed = gap * 3 + iconSize + (lines?.height ?: 0)
        val height = maxOf(context.dp(ACTION_HIGH), needed)
        setMeasuredDimension(width,
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
                MeasureSpec.getSize(heightMeasureSpec) else height)
    }

    override fun onDraw(canvas: Canvas) {
        val text = lines
        val top = (height - iconSize - (text?.height ?: 0) - if (text == null) 0 else gap) / 2
        val left = (width - iconSize) / 2
        icon.setBounds(left, top, left + iconSize, top + iconSize)
        icon.draw(canvas)
        if (text != null) {
            canvas.save()
            canvas.translate(0f, (top + iconSize + gap).toFloat())
            text.draw(canvas)
            canvas.restore()
        }
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/**
 * The floating bar of [ActionButton]s, equal, in as few rows as let every label be read: labels
 * wrap between words, and buttons move to another row before a word would be cut. Only if a word
 * is wider than the whole row does none have a label.
 */
class ActionRow(context: Context) : ViewGroup(context) {
    private var perRow = 1

    init {
        background = context.rounded(R.color.bar, Radius.BAR, R.color.line)
    }

    private fun button(i: Int) = getChildAt(i) as ActionButton

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val needed = (0 until childCount).maxOf { button(it).labelWidth }
        val fits = (1..childCount).asSequence()
            .map { rows -> (childCount + rows - 1) / rows }
            .firstOrNull { width / it >= needed }
        perRow = fits ?: childCount
        val cell = MeasureSpec.makeMeasureSpec(width / perRow, MeasureSpec.EXACTLY)
        var height = 0
        for (i in 0 until childCount) {
            button(i).labelled = fits != null
            button(i).forceLayout()
            button(i).measure(cell, MeasureSpec.UNSPECIFIED)
            height = maxOf(height, button(i).measuredHeight)
        }
        val tall = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) button(i).measure(cell, tall)
        setMeasuredDimension(width, height * ((childCount + perRow - 1) / perRow))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            // Right to left, the first button is on the right.
            val column = if (layoutDirection == LAYOUT_DIRECTION_RTL) perRow - 1 - i % perRow
                else i % perRow
            val child = button(i)
            val x = column * child.measuredWidth
            val y = i / perRow * child.measuredHeight
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }
}
