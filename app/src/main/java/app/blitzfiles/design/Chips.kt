package app.blitzfiles.design

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import app.blitzfiles.R

/** At each side of a chip's words where they have room, dp. */
const val CHIP_PAD = 14
/** Between chips side by side, dp. */
const val CHIP_GAP = 8
/** A chip's fill is this much less high, dp, at top and bottom than what is pressed. */
private const val CHIP_INSET = 6
/** What a chip's height keeps around its words: its insets and their own room, dp. */
private const val CHIP_ROOM = 28

/** What TalkBack calls a chip: on or off by itself, or one of several. */
const val TOGGLE_ROLE = "android.widget.ToggleButton"
const val RADIO_ROLE = "android.widget.RadioButton"

/**
 * A pill that is on or off, which [paintChip] says. With no [role] it is neither: a plain button
 * to TalkBack.
 */
fun filterChip(
    context: Context, role: String? = TOGGLE_ROLE, onClick: () -> Unit,
) = TextView(context).apply {
    style(TextStyle.BUTTON)
    gravity = Gravity.CENTER
    maxLines = 1
    // The shape, 12dp less, grows with its words.
    minHeight = maxOf(context.dp(Space.TOUCH), paint.fontSpacing.toInt() + context.dp(CHIP_ROOM))
    minWidth = context.dp(Space.TOUCH)
    setOnClickListener { onClick() }
    foreground = context.pressRounded(Radius.PILL, 0, context.dp(CHIP_INSET))
    if (role != null) accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = role
            info.isCheckable = true
            @Suppress("DEPRECATION")
            info.isChecked = host.isSelected
        }
    }
}

/** The one [chip] that stands above the dock, over a list it does something with. */
fun chipOverDock(chip: TextView): View = FrameLayout(chip.context).apply {
    setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
    // Long words take a second line.
    chip.maxLines = Int.MAX_VALUE
    paintChip(chip, false, context.dp(Space.EDGE))
    addView(chip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
        FrameLayout.LayoutParams.WRAP_CONTENT))
}

/**
 * Off, a chip is its words on [ground]. On, it is filled with the accent, and TalkBack says it
 * is checked. The label stays where it is. [pad] is the room at each side of it, pixels.
 */
fun paintChip(
    chip: TextView, checked: Boolean, pad: Int, @ColorRes ground: Int = R.color.surface_high,
) {
    val context = chip.context
    chip.isSelected = checked
    chip.setTextColor(context.getColor(if (checked) R.color.on_accent else R.color.ink))
    // 36dp to see, in a 48dp target.
    chip.background = context.insetRounded(if (checked) R.color.accent else ground, Radius.PILL,
        0, context.dp(CHIP_INSET))
    // After the background, whose own padding would replace it.
    chip.setPadding(pad, 0, pad, 0)
}
