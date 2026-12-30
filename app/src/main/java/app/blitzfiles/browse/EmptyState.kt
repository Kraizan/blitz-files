package app.blitzfiles.browse

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.text.LineBreaker
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import app.blitzfiles.R
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.title
import app.blitzfiles.ops.Look
import app.blitzfiles.ops.textButton

private const val HEADLINE = 22f
/** Where the middle of it all stands, of the height there is. */
private const val MIDDLE = 0.45f
/** A smaller picture than this is left out. */
private const val LEAST_PICTURE = 64
private const val UNDER_PICTURE = 18
private const val UNDER_HEADLINE = 6
private const val SIDE = 32
private const val WIDEST = 420

/** An empty place: what it says, and its picture. */
class Empty(
    @param:StringRes val headline: Int, @param:StringRes val line: Int,
    val shape: Shape, val glyph: Int = 0, val letters: String? = null,
)

/**
 * What an empty place shows, in the middle of the room between header and dock: a picture, a
 * headline and a line. It scrolls where even the words are too high for the room.
 */
@SuppressLint("ViewConstructor")
class EmptyState(context: Context) : ScrollView(context) {
    private val picture = EmptyPicture(context)
    private fun words(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(context.getColor(color))
        gravity = Gravity.CENTER_HORIZONTAL
        breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
    }
    private val headline = words(HEADLINE, R.color.ink)
    private val line = words(Style.BODY, R.color.ink_soft).apply {
        setPadding(0, context.dp(UNDER_HEADLINE), 0, 0)
    }
    private var button: Button? = null
    private var shown: Empty? = null

    /** The height to stand in. */
    private var room = 0

    private val group = object : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val wide = minOf(width - context.dp(SIDE) * 2, context.dp(WIDEST))
            val across = MeasureSpec.makeMeasureSpec(maxOf(0, wide), MeasureSpec.EXACTLY)
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            text.measure(across, free)
            button?.takeIf { it.visibility != GONE }?.measure(free, free)
            val left = room - text.measuredHeight - buttonHigh() - context.dp(UNDER_PICTURE)
            var high = minOf(left - context.dp(Space.SMALL) * 2, context.dp(PICTURE_HIGH))
            if (high < context.dp(LEAST_PICTURE)) high = 0
            picture.measure(
                MeasureSpec.makeMeasureSpec(high * PICTURE_WIDE / PICTURE_HIGH, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(high, MeasureSpec.EXACTLY))
            setMeasuredDimension(width, maxOf(room, content()))
        }

        private fun buttonHigh() = button?.takeIf { it.visibility != GONE }
            ?.let { it.measuredHeight + context.dp(Space.MID) } ?: 0

        private fun content() = text.measuredHeight + buttonHigh() +
            if (picture.measuredHeight > 0) picture.measuredHeight + context.dp(UNDER_PICTURE) else 0

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            fun put(view: View, top: Int) {
                val left = (width - view.measuredWidth) / 2
                view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
            }
            var top = ((room * MIDDLE).toInt() - content() / 2)
                .coerceIn(0, maxOf(0, height - content()))
            put(picture, top)
            if (picture.measuredHeight > 0) top += picture.measuredHeight + context.dp(UNDER_PICTURE)
            put(text, top)
            button?.takeIf { it.visibility != GONE }
                ?.let { put(it, top + text.measuredHeight + context.dp(Space.MID)) }
        }
    }

    /** Read out as one. */
    private val text = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isScreenReaderFocusable = true
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(headline)
        addView(line)
    }

    init {
        isVerticalScrollBarEnabled = false
        group.addView(picture)
        group.addView(text)
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** [action], if any, is a button under the words, named [label]. */
    fun show(empty: Empty, @StringRes label: Int = 0, action: (() -> Unit)? = null) {
        if (empty !== shown) {
            shown = empty
            picture.show(empty.shape, empty.glyph, empty.letters)
            headline.title(context.getString(empty.headline))
            line.setText(empty.line)
        }
        if (action != null) {
            val made = button ?: context.textButton(context.getString(label), Look.FILLED) {}.also {
                button = it
                group.addView(it)
            }
            made.visibility = VISIBLE
            made.setOnClickListener { action() }
        } else {
            button?.visibility = GONE
        }
        group.requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val next = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        if (next != room) {
            room = next
            group.forceLayout()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
