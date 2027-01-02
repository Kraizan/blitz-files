package app.blitzfiles.design

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import app.blitzfiles.R


/** A grouped card: rows on one surface, each but the first under a line that starts at [inset] dp. */
class GroupCard(context: Context, inset: Int = Space.EDGE) : LinearLayout(context) {
    private val inset = context.dp(inset).toFloat()
    private val line = Paint().apply { color = context.getColor(R.color.line) }
    private val thick = maxOf(1, context.dp(Style.LINE)).toFloat()

    init {
        orientation = VERTICAL
        background = context.rounded(R.color.surface, Radius.CARD)
        clipToOutline = true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        var above = false
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            if (above) canvas.drawRect(inset, child.top.toFloat(), width.toFloat(),
                child.top + thick, line)
            above = true
        }
    }
}

/**
 * A row of a card or a list: an icon in the accent, a name over a second line, and what follows
 * it. It grows with its words and is pressed as a whole.
 */
@SuppressLint("ViewConstructor")
class ListRow(
    context: Context, @DrawableRes icon: Int, label: String, detail: String = "",
    @DrawableRes trailing: Int = R.drawable.ic_chevron, onClick: () -> Unit,
) : LinearLayout(context) {
    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(Space.ROW - Space.SMALL)
        setPadding(context.dp(Space.EDGE), context.dp(Space.SMALL), context.dp(Space.MID),
            context.dp(Space.SMALL))
        foreground = context.pressTint()
        isFocusable = true
        setOnClickListener { onClick() }
        val side = context.dp(Style.ICON)
        addView(ImageView(context).apply { setImageDrawable(context.icon(icon, R.color.accent)) },
            LayoutParams(side, side).apply { marginEnd = context.dp(Space.PICTURE_GAP) })
        val words = LinearLayout(context).apply { orientation = VERTICAL }
        words.addView(TextView(context).apply {
            text = label
            style(TextStyle.ITEM)
        })
        if (detail.isNotEmpty()) words.addView(TextView(context).apply {
            text = detail
            style(TextStyle.DETAIL)
        })
        addView(words, LayoutParams(0, WRAP, 1f))
        if (trailing != 0) {
            val small = context.dp(Style.ICON_SMALL)
            addView(ImageView(context).apply {
                setImageDrawable(context.icon(trailing, R.color.ink_soft))
            }, LayoutParams(small, small))
        }
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/** A section's name, and what is pressed at its end, both on one baseline. */
@SuppressLint("ViewConstructor")
class SectionHeader(
    context: Context, label: String, action: String = "", onAction: () -> Unit = {},
) : LinearLayout(context) {
    val title = TextView(context).apply {
        text = label
        style(TextStyle.SECTION)
        isAccessibilityHeading = true
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    val button = if (action.isEmpty()) null else context.textButton(action, onClick = onAction)

    init {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = true
        minimumHeight = context.dp(Space.TOUCH)
        setPadding(context.dp(Space.EDGE), 0, context.dp(if (button == null) Space.EDGE else 0), 0)
        addView(title, LayoutParams(0, WRAP, 1f))
        button?.let { addView(it) }
    }
}

/**
 * A card that scrolls sideways with others: an icon in the accent, a name and a line under it.
 * The name has its middle left out past [WIDEST_NAME] dp.
 */
@SuppressLint("ViewConstructor")
class ChipCard(
    context: Context, name: String, detail: String, private val held: String,
    icon: View,
) : LinearLayout(context) {
    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(Space.ROW)
        minimumWidth = context.dp(LEAST)
        setPadding(context.dp(Space.MID), context.dp(Space.SMALL), context.dp(Space.EDGE),
            context.dp(Space.SMALL))
        surface()
        isFocusable = true
        isLongClickable = true
        val side = context.dp(Style.ICON_SMALL)
        addView(icon, LayoutParams(side, side).apply { marginEnd = context.dp(Space.SMALL) })
        val words = LinearLayout(context).apply { orientation = VERTICAL }
        words.addView(TextView(context).apply {
            text = name
            style(TextStyle.VALUE_SMALL)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            maxWidth = context.dp(WIDEST_NAME)
        })
        if (detail.isNotEmpty()) words.addView(TextView(context).apply {
            text = detail
            style(TextStyle.LABEL)
        })
        addView(words)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.open)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_LONG_CLICK, held))
    }

    private companion object {
        const val WIDEST_NAME = 180
        const val LEAST = 112
    }
}

/** An icon for a [ChipCard]. */
fun Context.accentIcon(@DrawableRes id: Int) = ImageView(this).apply {
    setImageDrawable(icon(id, R.color.accent))
}
