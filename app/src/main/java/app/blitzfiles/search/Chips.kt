package app.blitzfiles.search

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressSlant

/** What a chip's height keeps around its words: its insets and their own room, dp. */
private const val CHIP_ROOM = 28

/** A slanted chip that is on or off, which [paintChip] says. */
fun filterChip(context: Context, onClick: () -> Unit) = TextView(context).apply {
    textSize = Style.SECONDARY
    typeface = Style.BOLD
    gravity = Gravity.CENTER
    maxLines = 1
    // The shape, 12dp less, grows with its words.
    minHeight = maxOf(context.dp(Space.TOUCH), paint.fontSpacing.toInt() + context.dp(CHIP_ROOM))
    minWidth = context.dp(Space.TOUCH)
    setOnClickListener { onClick() }
    val lean = context.dp(Style.CHIP_CUT).toFloat()
    foreground = context.pressSlant(lean, lean, context.dp(Style.CHIP_INSET))
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.ToggleButton"
            info.isCheckable = true
            @Suppress("DEPRECATION")
            info.isChecked = host.isSelected
        }
    }
}

/**
 * Off, a kind of file is its colour on [ground]. On, it is filled with it, and TalkBack says it
 * is checked. The label stays where it is. [pad] is the room at each side of it, pixels.
 */
fun paintChip(
    chip: TextView, icon: Int?, checked: Boolean, pad: Int, @ColorRes ground: Int = R.color.panel,
) {
    val context = chip.context
    val tone = icon?.let(Tone::of)
    @ColorRes val ink = if (checked) tone?.on ?: R.color.on_strong else tone?.mark ?: R.color.ink
    @ColorRes val fill = if (checked) tone?.fill ?: R.color.strong else ground
    chip.isSelected = checked
    chip.setTextColor(context.getColor(ink))
    val cut = context.dp(Style.CHIP_CUT).toFloat()
    // 36dp to see, in a 48dp target.
    chip.background = Slant(context.getColor(fill), cut, cut, context.dp(Style.CHIP_INSET))
    // After the background, whose own padding would replace it.
    chip.setPadding(pad, 0, pad, 0)
}
