package app.blitzfiles.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import app.blitzfiles.R

/** The least height of an entry, and the switch's line and knob, dp. */
private const val ENTRY_HIGH = 56
private const val SWITCH_LINE = 2
private const val SWITCH_KNOB = 14

/**
 * A line of the menu or of settings. Without an [action] it is a section's name. [checked] is null
 * unless it is a choice; [single] marks one of several, and otherwise it is on or off.
 */
class SheetItem(
    val label: String,
    val checked: Boolean? = null,
    val detail: String? = null,
    val single: Boolean = true,
    /** What the row is set to, shown at its end. */
    val value: String? = null,
    /** A line that matters less than the rest. */
    val quiet: Boolean = false,
    /** Drawn before the label, in a sheet. */
    @param:DrawableRes val icon: Int = 0,
    val action: (() -> Unit)? = null,
)

/** Shows [items] in [column], keeping its views, and with them TalkBack's place, if it can. */
fun showItems(context: Context, column: LinearLayout, items: List<SheetItem>) {
    if (column.childCount != items.size) {
        column.removeAllViews()
        items.forEach {
            column.addView(itemView(context, it.action == null), ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
    items.forEachIndexed { i, item -> bind(context, column.getChildAt(i) as TextView, item) }
}

private fun itemView(context: Context, section: Boolean) = TextView(context).apply {
    gravity = Gravity.CENTER_VERTICAL
    val side = context.dp(Space.EDGE)
    if (section) {
        textSize = Style.DETAIL
        typeface = Style.BOLD
        setTextColor(context.getColor(R.color.ink_soft))
        setPadding(side, context.dp(Space.MID), side, context.dp(Space.TIGHT))
        isAccessibilityHeading = true
    } else {
        textSize = Style.BODY
        setTextColor(context.getColor(R.color.ink))
        minHeight = context.dp(ENTRY_HIGH)
        setPadding(side, context.dp(Space.SMALL), side, context.dp(Space.SMALL))
        foreground = context.pressTint()
    }
}

private fun bind(context: Context, view: TextView, item: SheetItem) {
    view.text = if (item.detail == null) item.label else {
        SpannableString("${item.label}\n${item.detail}").apply {
            val from = item.label.length + 1
            setSpan(RelativeSizeSpan(13f / 16f), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(context.getColor(R.color.ink_soft)), from, length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    val action = item.action ?: return
    view.setOnClickListener { action() }
    val checked = item.checked
    if (item.quiet) {
        view.textSize = Style.DETAIL
        view.setTextColor(context.getColor(R.color.ink_soft))
    }
    // One of several is ticked; on or off is a switch; a value is written out.
    val end = when {
        item.value != null -> null
        checked == null -> null
        !item.single -> Switch(context, checked)
        checked -> context.tintedIcon(R.drawable.ic_check)
        // The tick's room is kept, so that choosing moves nothing.
        else -> ColorDrawable(0)
    }?.apply { setBounds(0, 0, context.dp(if (this is Switch) 44 else 20), context.dp(if (this is Switch) 24 else 20)) }
    view.setCompoundDrawablesRelative(null, null, end, null)
    item.value?.let { view.text = context.getString(R.string.problem_line, item.label, it) }
    view.accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            if (checked == null) {
                info.className = "android.widget.Button"
                return
            }
            info.className =
                if (item.single) "android.widget.RadioButton" else "android.widget.Switch"
            info.isCheckable = true
            info.isChecked = checked
        }
    }
}

/** A square switch: filled with the knob at the far end when on. */
class Switch(context: Context, private val on: Boolean) : Drawable() {
    private val line = context.dp(SWITCH_LINE).toFloat()
    private val knob = context.dp(SWITCH_KNOB).toFloat()
    private val paint = Paint().apply {
        color = context.getColor(if (on) R.color.strong else R.color.ink_soft)
        strokeWidth = line
    }
    private val over = Paint().apply { color = context.getColor(R.color.sheet) }

    override fun draw(canvas: Canvas) {
        val box = RectF(bounds)
        paint.style = if (on) Paint.Style.FILL else Paint.Style.STROKE
        if (!on) box.inset(line / 2, line / 2)
        canvas.drawRect(box, paint)
        paint.style = Paint.Style.FILL
        val margin = (bounds.height() - knob) / 2
        val x = bounds.left + if (on) bounds.width() - margin - knob else margin
        canvas.drawRect(x, bounds.top + margin, x + knob, bounds.top + margin + knob,
            if (on) over else paint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(filter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
