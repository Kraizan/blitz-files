package app.blitzfiles.view.media

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.blitzfiles.R
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.tintedIcon

/** A position line shorter than this gets a row of its own, dp. */
private const val LEAST_LINE = 120
private const val LINE_THICK = 6

/** Gives an icon button another icon and name, only when they change. */
internal fun ImageButton.showAs(@DrawableRes icon: Int, @StringRes name: Int, color: Int? = null) {
    if (tag == icon) return
    tag = icon
    setImageDrawable(context.tintedIcon(icon).apply { color?.let { setTint(context.getColor(it)) } })
    contentDescription = context.getString(name)
}

/**
 * Play or pause, position, times and mute for [pane], for the viewer's bottom area. One row, or
 * two where the line would be too short: the line above, the rest under it.
 */
@SuppressLint("ViewConstructor")
class VideoControls(context: Context, pane: VideoPane) : ViewGroup(context) {
    private val playback = pane.playback
    private val play = context.iconButton(R.drawable.ic_play, R.string.media_play) { playback.toggle() }
    private val elapsed = time()
    private val total = time()
    private val line = SeekLine(context, playback, LINE_THICK, null, R.color.spark, R.color.viewer_press)
    private val mute = context.iconButton(R.drawable.ic_sound_on, R.string.media_mute) {
        playback.muted = !playback.muted
        update()
    }
    private var stacked = false
    private val listener = ::update

    private fun time() = TextView(context).apply {
        textSize = Style.SECONDARY
        typeface = Style.MEDIUM
        setTextColor(context.getColor(R.color.viewer_ink))
        fontFeatureSettings = "tnum"
        gravity = Gravity.CENTER
        maxLines = 1
    }

    init {
        // Time runs left to right in every language.
        layoutDirection = LAYOUT_DIRECTION_LTR
        listOf(play, elapsed, line, total, mute).forEach(::addView)
    }

    private fun update() {
        val model = playback.model
        play.showAs(if (model.wantsPlay) R.drawable.ic_pause else R.drawable.ic_play,
            if (model.wantsPlay) R.string.media_pause else R.string.media_play, R.color.viewer_ink)
        mute.showAs(if (playback.muted) R.drawable.ic_sound_off else R.drawable.ic_sound_on,
            if (playback.muted) R.string.media_unmute else R.string.media_mute,
            R.color.viewer_ink)
        set(elapsed, clock(playback.positionMs))
        // Unknown until it has been loaded: nothing rather than a wrong 0:00.
        set(total, if (playback.durationMs > 0) clock(playback.durationMs) else "")
        line.update()
    }

    private fun set(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        playback.addListener(listener)
        playback.watchers.add(this)
        update()
        playback.refresh()
    }

    override fun onDetachedFromWindow() {
        playback.removeListener(listener)
        playback.watchers.remove(this)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) playback.refresh()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val button = MeasureSpec.makeMeasureSpec(context.dp(Space.TOUCH), MeasureSpec.EXACTLY)
        play.measure(button, button)
        mute.measure(button, button)
        // As wide as the total needs, so that the line doesn't move as the time runs.
        val wide = (total.paint.measureText(total.text.toString().ifEmpty { clock(0) })).toInt() +
            context.dp(Space.SMALL) * 2
        val timeSpec = MeasureSpec.makeMeasureSpec(wide, MeasureSpec.EXACTLY)
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        elapsed.measure(timeSpec, any)
        total.measure(timeSpec, any)
        val row = maxOf(context.dp(Space.TOUCH), elapsed.measuredHeight)
        val left = width - context.dp(Space.BUTTON_EDGE) * 2 - context.dp(Space.TOUCH) * 2 - wide * 2
        stacked = left < context.dp(LEAST_LINE)
        line.measure(MeasureSpec.makeMeasureSpec(
            if (stacked) width - context.dp(Space.EDGE) * 2 else left, MeasureSpec.EXACTLY), any)
        setMeasuredDimension(width, if (stacked) line.measuredHeight + row else row)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val rowTop = if (stacked) line.measuredHeight else 0
        val rowHigh = b - t - rowTop
        fun place(view: View, x: Int) {
            val y = rowTop + (rowHigh - view.measuredHeight) / 2
            view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
        }
        val edge = context.dp(Space.BUTTON_EDGE)
        place(play, edge)
        place(elapsed, play.right)
        place(mute, width - edge - mute.measuredWidth)
        place(total, mute.left - total.measuredWidth)
        if (stacked) {
            val x = context.dp(Space.EDGE)
            line.layout(x, 0, x + line.measuredWidth, line.measuredHeight)
        } else {
            place(line, elapsed.right)
        }
    }
}
