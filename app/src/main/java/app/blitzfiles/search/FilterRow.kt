package app.blitzfiles.search

import kotlin.math.ceil
import app.blitzfiles.design.Style
import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.design.CHIP_GAP
import app.blitzfiles.design.CHIP_PAD
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import app.blitzfiles.design.filterChip
import app.blitzfiles.design.icon
import app.blitzfiles.design.paintChip

/** At each side of the button's icon, which makes it as wide as a finger needs, dp. */
private const val BUTTON_PAD = 14
/** At each side of a chip's words, as much as fits them all first, dp. */
private val CHIP_PADS = intArrayOf(CHIP_PAD, 11, 9)
/** The most one chip is widened so that the row ends where it should, dp; more is a wide window. */
private const val MOST_STRETCH = 32
private const val ICON_GAP = 4

/**
 * The row above the search field: the button that opens the filters, then as many chips as fit.
 * It never scrolls; the panel has them all.
 */
@SuppressLint("ViewConstructor")
class FilterRow(
    context: Context,
    private val onPanel: () -> Unit,
    private val onPick: (SearchFilters) -> Unit,
) : ViewGroup(context) {
    private val button: TextView = filterChip(context, role = null, onClick = onPanel)
    private var chips: List<RowChip> = emptyList()
    private var count = -1
    private var shown = 0
    private var touched = false
    /** What arrived while a finger was down. */
    private var waiting: (() -> Unit)? = null

    init {
        addView(button)
    }

    fun show(next: List<RowChip>, on: Int) {
        // Nothing moves under a finger.
        if (touched) {
            waiting = { show(next, on) }
            return
        }
        // Newer than anything still waiting.
        waiting = null
        if (next == chips && on == count) return
        chips = next
        if (on != count) {
            count = on
            button.text = if (on == 0) "" else on.toString()
            paintChip(button, null, on > 0, context.dp(BUTTON_PAD))
            padButton()
            button.compoundDrawablePadding = if (on > 0) context.dp(ICON_GAP) else 0
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(context.icon(
                R.drawable.ic_filters, if (on > 0) R.color.on_strong else R.color.ink),
                null, null, null)
            // Not a toggle: it opens the panel.
            button.isSelected = false
            button.contentDescription = if (on == 0) context.getString(R.string.filters)
                else context.resources.getQuantityString(R.plurals.filters_on, on, on)
        }
        // Chips keep their views, and with them TalkBack's place.
        while (childCount - 1 < chips.size) {
            val at = childCount - 1
            addView(filterChip(context) { chips.getOrNull(at)?.let { onPick(it.next) } })
        }
        chips.forEachIndexed { i, chip ->
            val view = getChildAt(i + 1) as TextView
            val words = chip.name ?: context.getString(chip.label)
            if (view.text.toString() != words) view.text = words
            view.visibility = VISIBLE
            paintChip(view, chip.icon, chip.on, context.dp(CHIP_PADS[0]))
        }
        for (i in chips.size + 1 until childCount) getChildAt(i).visibility = GONE
        requestLayout()
    }

    /**
     * How wide the button is whatever it counts: room for the icon and one digit. A wider button
     * would take from the chips, which would all change width as a filter is turned on.
     */
    private val buttonWide get() = context.dp(BUTTON_PAD * 2 + Style.ICON + ICON_GAP) +
        ceil(button.paint.measureText("0")).toInt()

    /** Centres what the button holds in [buttonWide]. */
    private fun padButton() {
        val words = button.text.toString()
        val held = context.dp(Style.ICON) + if (words.isEmpty()) 0
            else context.dp(ICON_GAP) + ceil(button.paint.measureText(words)).toInt()
        val spare = maxOf(0, buttonWide - held)
        button.setPadding(spare / 2, 0, spare - spare / 2, 0)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        // Again each time: the text size may have been changed.
        padButton()
        button.measure(MeasureSpec.makeMeasureSpec(buttonWide, MeasureSpec.EXACTLY), free)
        // The same margin at both ends.
        val room = width - context.dp(Space.EDGE) * 2
        val gap = context.dp(CHIP_GAP)
        var high = button.measuredHeight
        var widths = IntArray(0)
        for (pad in CHIP_PADS) {
            val px = context.dp(pad)
            widths = IntArray(chips.size) { i ->
                val view = getChildAt(i + 1) as TextView
                if (view.paddingLeft != px) view.setPadding(px, 0, px, 0)
                view.measure(free, free)
                high = maxOf(high, view.measuredHeight)
                view.measuredWidth
            }
            shown = fitting(widths, room, button.measuredWidth, gap)
            if (shown == chips.size) break
        }
        val tall = MeasureSpec.makeMeasureSpec(high, MeasureSpec.EXACTLY)
        val wider = stretched(widths.copyOf(shown), room, button.measuredWidth, gap,
            context.dp(MOST_STRETCH))
        for (i in 0..shown) {
            val view = getChildAt(i)
            val wide = if (i == 0) view.measuredWidth else wider[i - 1]
            view.measure(MeasureSpec.makeMeasureSpec(wide, MeasureSpec.EXACTLY), tall)
        }
        setMeasuredDimension(width, high)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var x = context.dp(Space.EDGE)
        for (i in 0 until childCount) {
            val view: View = getChildAt(i)
            // What doesn't fit has no size, which hides it from TalkBack too.
            if (i > shown) {
                view.layout(0, 0, 0, 0)
                continue
            }
            val left = if (rtl) r - l - x - view.measuredWidth else x
            view.layout(left, 0, left + view.measuredWidth, b - t)
            x += view.measuredWidth + context.dp(CHIP_GAP)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touched = true
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) {
            touched = false
            // After the tap, which is posted too.
            post {
                val next = waiting
                waiting = null
                next?.invoke()
            }
        }
        return handled
    }
}
