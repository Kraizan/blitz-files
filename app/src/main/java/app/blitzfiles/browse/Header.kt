package app.blitzfiles.browse

import app.blitzfiles.design.TextStyle
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.blitzfiles.R
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.spPx
import app.blitzfiles.design.title

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
/** The smallest a title gets, sp, before it is shortened. */
private const val SMALLEST_TITLE = 20f
/** A list row's picture and a day's name start about this far down, and a grid cell's less. */
const val ROW_INSET = 10
const val CELL_INSET = 4

/** How far to move a title's last baseline to have it [foot] above the foot of a view [height] high. */
internal fun titleShift(height: Int, foot: Int, lastBaseline: Int) = height - foot - lastBaseline

/**
 * A screen's title. A long one is set smaller before it is shortened, on the same baseline as
 * a full one.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
class TitleView(context: Context) : TextView(context) {
    private val full = context.spPx(TextStyle.SCREEN_TITLE.sp)
    private val least = context.spPx(SMALLEST_TITLE)
    private var two = false
    /** The face at its full size, to measure with. */
    private val fullPaint = TextPaint()
    private val metrics = Paint.FontMetricsInt()

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, full)
        setTextColor(context.getColor(R.color.ink))
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.BOTTOM
        isAccessibilityHeading = true
    }

    /** How far the baseline is above the view's foot. */
    var foot = 0
        private set

    // A new title may need no new width, yet its size has to be worked out again.
    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, after: Int) =
        requestLayout()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = minOf(MeasureSpec.getSize(widthMeasureSpec), maxWidth) - paddingStart - paddingEnd
        if (room > 0) {
            val wide = paint.measureText(text.toString()) * full / paint.textSize
            val size = if (wide <= room) full else maxOf(least, full * room / wide)
            // With large text, one too long even when small takes a second line.
            val long = resources.configuration.fontScale >= STACKS && wide * least / full > room
            if (long != two) {
                two = long
                isSingleLine = !long
                if (long) maxLines = 2
            }
            if (textSize != size) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        }
        // A title set smaller keeps the height, and so the baseline, of a full one in its face.
        fullPaint.set(paint)
        fullPaint.textSize = full
        fullPaint.getFontMetricsInt(metrics)
        val high = metrics.bottom - metrics.top
        if (minHeight != high) minHeight = high
        foot = metrics.bottom
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Bottom gravity puts a smaller face's baseline lower; this is what puts it back. */
    private fun shift(): Int {
        val lines = layout ?: return 0
        val last = super.getBaseline() +
            lines.getLineBaseline(lines.lineCount - 1) - lines.getLineBaseline(0)
        return titleShift(measuredHeight, foot, last)
    }

    // Where the words are drawn, not where the box would have put them.
    override fun getBaseline(): Int {
        val laid = super.getBaseline()
        return if (laid < 0) laid else laid + shift()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(0f, shift().toFloat())
        super.onDraw(canvas)
        canvas.restore()
    }
}

/** From this text size the count has a line of its own under the path. */
private const val STACKS = 1.5f

/**
 * The line under a title: the path at the start and the count at the end. With no path the
 * count stands at the start; with large text it goes under the path. A path that is only
 * hidden, as while selecting, keeps its room. Path and count share a baseline, [clear] above the
 * foot, whatever is shown; the path's targets reach up beside the title.
 */
@SuppressLint("ViewConstructor")
private class PathAndCount(context: Context, val path: View, val line: SoftLine) : ViewGroup(context) {
    /** On the title's own line, where there is no height for two. */
    var beside = false
        set(value) {
            field = value
            requestLayout()
        }
    /** The count starts where a title with a button before it does. */
    var indented = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }
    private var stacked = false
    private var shown = false
    /** From the last baseline down to what follows. */
    var clear = context.dp(Space.EDGE)
        set(value) {
            if (field == value) return
            field = value
            // Its parent asks for the same size as before, which would otherwise be kept.
            forceLayout()
        }
    /** Where the first baseline is. */
    var baselineAt = 0
        private set

    init {
        addView(path)
        addView(line)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val inner = (path as ViewGroup).getChildAt(0)
        val present = inner != null && inner.visibility != GONE
        shown = present && path.visibility == VISIBLE
        stacked = present && !beside && resources.configuration.fontScale >= STACKS
        val start = context.dp(if (shown && !stacked) Space.SMALL
            else if (indented && !beside) Space.BUTTON_EDGE + Space.TOUCH + Space.SMALL
            else Space.EDGE)
        if (line.paddingLeft != start) line.setPadding(start, 0, line.paddingRight, 0)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        line.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), free)
        val rest = if (stacked) width else maxOf(0, width - line.measuredWidth)
        val touch = context.dp(Space.TOUCH)
        baselineAt = if (beside) 0 else touch - if (stacked) context.dp(Space.EDGE) else clear
        (path as ViewGroup).getChildAt(0).let { (it as? PathLine)?.setBaseline(baselineAt) }
        path.measure(MeasureSpec.makeMeasureSpec(rest, MeasureSpec.EXACTLY), free)
        val first = if (present) maxOf(touch, path.measuredHeight) else touch
        setMeasuredDimension(width, when {
            beside -> maxOf(first, line.measuredHeight)
            stacked -> baselineAt + second() + clear
            else -> first
        })
    }

    /** From the path's baseline to the count's, when stacked. */
    private fun second() = line.measuredHeight + context.dp(Space.TIGHT)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        fun middle(view: View) = (b - t - view.measuredHeight) / 2
        // Beside the title they are centred on its line.
        val pathTop = if (beside) middle(path) else 0
        path.layout(0, pathTop, path.measuredWidth, pathTop + path.measuredHeight)
        val top = if (beside) middle(line)
            else baselineAt + (if (stacked && shown) second() else 0) - line.baseline
        val left = if (shown && !stacked) width - line.measuredWidth else 0
        line.layout(left, top, left + line.measuredWidth, top + line.measuredHeight)
    }
}

/**
 * The top of every screen: the title with its buttons, the line of path and count, and room for
 * a strip. In a short window the line joins the title's and the strip goes. Its height is the
 * same whether or not something is selected.
 */
@SuppressLint("ViewConstructor")
class ScreenHeader(context: Context) : LinearLayout(context) {
    val title = TitleView(context).apply { id = R.id.toolbar_title }
    val line = SoftLine(context).apply {
        setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
    }
    /** Where the path goes. */
    val path = FrameLayout(context)
    /** Where the strip goes. */
    val under = FrameLayout(context)
    val row = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(Space.TITLE)
        setPadding(0, context.dp(Space.TIGHT), context.dp(Space.BUTTON_EDGE), context.dp(Space.TIGHT))
        addView(title, LayoutParams(0, WRAP, 1f))
    }
    private val second = PathAndCount(context, path, line)
    private var short = false
    private var bare = false
    private val capitals = Rect().also { line.paint.getTextBounds("H", 0, 1, it) }.height()

    /** While a button stands before the title, the line under it starts where the title does. */
    var indented: Boolean
        get() = second.indented
        set(value) {
            second.indented = value
        }

    /** How far into the first thing under the header its ink starts. */
    var inset = context.dp(ROW_INSET)
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    init {
        orientation = VERTICAL
        title.setPaddingRelative(context.dp(Space.EDGE), 0, context.dp(Space.SMALL), 0)
        addView(row, LayoutParams(MATCH, WRAP))
        addView(second, LayoutParams(MATCH, WRAP))
        addView(under, LayoutParams(MATCH, WRAP))
        // Its buttons are ahead of a path target that reaches up to them.
        row.translationZ = 1f
        clipChildren = false
        arrange()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        place(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The row centres boxes, and a title's box has more room over its capitals than under.
        val shift = if (title.lineCount > 1) 0f else {
            title.paint.getTextBounds("H", 0, 1, ink)
            title.top + title.baseline - ink.height() / 2f - row.height / 2f
        }
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            if (child is ImageButton) child.translationY = shift
        }
    }

    private val ink = Rect()

    /** Sets the line under the title by the two baselines, not by the boxes. */
    private fun place(widthMeasureSpec: Int) {
        val params = second.layoutParams as LayoutParams
        if (short || bare) {
            params.topMargin = 0
            return
        }
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        row.measure(widthMeasureSpec, free)
        val strip = under.getChildAt(0)
        val stripped = strip != null && strip.visibility != GONE
        second.clear = context.dp(Space.EDGE) - if (stripped) 0 else inset
        second.measure(widthMeasureSpec, free)
        // The row centres the title, whose baseline is a fixed way above its foot.
        val baseline = (row.measuredHeight + title.measuredHeight) / 2 - title.foot
        params.topMargin = baseline + context.dp(Space.TITLE_LINE) + capitals -
            second.baselineAt - row.measuredHeight
    }

    /** A page with neither path nor count has no line for them. */
    fun titleOnly() {
        bare = true
        second.visibility = GONE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Once a test window has put its own numbers back.
        post(::arrange)
    }

    private fun arrange() {
        val next = resources.configuration.screenHeightDp < Space.SHORT
        if (next == short) return
        short = next
        (second.parent as ViewGroup).removeView(second)
        second.beside = next
        under.visibility = if (next) GONE else VISIBLE
        title.maxWidth = if (next) {
            context.dp(minOf(resources.configuration.screenWidthDp, Space.WIDEST) * 2 / 5)
        } else {
            Int.MAX_VALUE
        }
        title.layoutParams = if (next) LayoutParams(WRAP, WRAP) else LayoutParams(0, WRAP, 1f)
        if (next) row.addView(second, row.indexOfChild(title) + 1, LayoutParams(0, WRAP, 1f))
        else addView(second, 1, LayoutParams(MATCH, WRAP))
        if (bare) second.visibility = GONE
    }

    /** A button at the end of the title's row. */
    fun tool(@DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit): ImageButton =
        context.iconButton(icon, label, onClick).also {
            row.addView(it, LayoutParams(context.dp(Space.TOUCH), context.dp(Space.TOUCH)))
        }

    private var clear: View? = null

    /** The button before the title that ends a selection; [selected] shows it while there is one. */
    fun clearTool(onClick: () -> Unit) {
        clear = context.iconButton(R.drawable.ic_close, R.string.clear_selection, onClick).also {
            row.addView(it, 0, LayoutParams(context.dp(Space.TOUCH), context.dp(Space.TOUCH))
                .apply { marginStart = context.dp(Space.BUTTON_EDGE) })
            it.visibility = View.GONE
        }
    }

    /** While [count] things are selected the title says so; else it is [name]. */
    fun selected(count: Int, @StringRes name: Int) {
        val selecting = count > 0
        clear?.visibility = if (selecting) View.VISIBLE else View.GONE
        indented = selecting
        title.setPaddingRelative(context.dp(if (selecting) Space.SMALL else Space.EDGE),
            title.paddingTop, title.paddingEnd, 0)
        title.title(if (selecting) {
            context.resources.getQuantityString(R.plurals.selected, count, count)
        } else context.getString(name))
    }
}
