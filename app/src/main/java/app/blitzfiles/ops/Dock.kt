package app.blitzfiles.ops

import androidx.annotation.ColorRes
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import androidx.annotation.DrawableRes
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.core.Perf
import app.blitzfiles.design.Motion
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TapView
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.pressTint
import kotlin.math.ceil

/** The selection mark: how far it slides in, and its tick, dp. */
private const val MARK_TRAVEL = 16
private const val TICK = 22
/** The least height of one of the dock's actions, dp. */
private const val ACTION_HIGH = 56
/** A range being dragged scrolls the list this near its ends, by this much a frame, dp. */
private const val SCROLL_EDGE = 56
private const val SCROLL_STEP = 8

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
/**
 * The selection mark: a square ink box with a spark tick, that takes the icon's place and slides
 * in from the leading side.
 */
class SelectionMark(context: Context, box: Int = Space.PICTURE, tickSize: Int = TICK) {
    private val side = context.dp(box).toFloat()
    private val travel = context.dp(MARK_TRAVEL)
    private val fill = Paint().apply { color = context.getColor(R.color.tick_box) }
    private val tick = context.icon(R.drawable.ic_check, R.color.tick).apply {
        val size = context.dp(tickSize)
        val at = (context.dp(box) - size) / 2
        setBounds(at, at, at + size, at + size)
    }

    /** [progress] goes from 0, not yet there, to 1. [left] is where it rests. */
    fun draw(canvas: Canvas, view: View, left: Float, top: Float, progress: Float) {
        val from = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) travel else -travel
        val alpha = (255 * progress).toInt()
        fill.alpha = alpha
        tick.alpha = alpha
        canvas.save()
        canvas.translate(left + (1 - progress) * from, top)
        canvas.drawRect(0f, 0f, side, side, fill)
        tick.draw(canvas)
        canvas.restore()
    }

    val blockHeight get() = side

    companion object {
        /** How far in a mark that started at [since] has come. Still if animations are off. */
        fun progress(since: Long): Float {
            if (since == 0L || !Motion.on) return 1f
            return ((Perf.now() - since) / 1e6f / Motion.MARK).coerceIn(0f, 1f)
        }
    }
}

/** One of the dock's actions: an icon over its name. The name is left out where it can't fit. */
@SuppressLint("ViewConstructor")
class ActionButton(
    context: Context, @DrawableRes iconId: Int, private val label: String,
    /** Of the icon and the label: the viewer's bars are dark in both themes. */
    @ColorRes tint: Int = R.color.ink,
    onClick: () -> Unit,
) : TapView(context) {
    private val icon = context.icon(iconId, tint)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, Style.SMALL, resources.displayMetrics)
        typeface = Style.BOLD
        color = context.getColor(tint)
    }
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
        foreground = context.pressTint()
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
        val top = (height - iconSize - (text?.height ?: 0)) / 2
        val left = (width - iconSize) / 2
        icon.setBounds(left, top, left + iconSize, top + iconSize)
        icon.draw(canvas)
        if (text != null) {
            canvas.save()
            canvas.translate(0f, (top + iconSize).toFloat())
            text.draw(canvas)
            canvas.restore()
        }
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/**
 * Equal [ActionButton]s, in as few rows as let every label be read: labels wrap between words,
 * and buttons move to another row before a word would be cut. Only if a word is wider than the
 * whole row does none have a label.
 */
class ActionRow(context: Context) : ViewGroup(context) {
    private var perRow = 1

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

/** How a text button looks: words alone, a quiet pill, or the pill of the main action. */
enum class Look { PLAIN, TONAL, FILLED, DANGER }

/** A text button, at least 48dp each way. */
fun Context.textButton(
    text: CharSequence, look: Look = Look.PLAIN, onClick: () -> Unit,
) = Button(this).apply {
    this.text = text
    isAllCaps = false
    textSize = Style.SECONDARY
    typeface = Style.BOLD
    setTextColor(getColor(when (look) {
        Look.FILLED -> R.color.on_strong
        Look.DANGER -> R.color.on_danger
        else -> R.color.ink
    }))
    background = when (look) {
        Look.PLAIN -> null
        Look.TONAL -> ColorDrawable(getColor(R.color.tonal))
        Look.FILLED -> ColorDrawable(getColor(R.color.strong))
        Look.DANGER -> ColorDrawable(getColor(R.color.danger))
    }
    foreground = pressTint()
    minHeight = dp(Space.TOUCH)
    minimumHeight = dp(Space.TOUCH)
    minWidth = dp(Space.TOUCH)
    minimumWidth = dp(Space.TOUCH)
    setPadding(dp(Space.EDGE), dp(Space.TIGHT), dp(Space.EDGE), dp(Space.TIGHT))
    stateListAnimator = null
    setOnClickListener { onClick() }
}

/**
 * Long press, then drag, selects a range. It takes over the touches once [begin] has been called
 * from the long press. [RangeGesture] decides what the finger's movement means.
 */
class DragSelect(
    private val list: RecyclerView,
    /** Stretches the range to the entry at a position of the list shown. */
    private val reach: (gesture: RangeGesture, position: Int) -> Unit,
    /** The finger that long-pressed has lifted, or the gesture was taken away. */
    private val released: () -> Unit,
) : RecyclerView.OnItemTouchListener {
    private val gesture = RangeGesture(ViewConfiguration.get(list.context).scaledTouchSlop.toFloat())
    /** The long press's finger is still down, whether or not a range can still follow it. */
    private var pressing = false
    /** Where the finger is on the screen: the list may move under it. */
    private var x = 0f
    private var y = 0f
    /** Where the long press was: the list only scrolls for a finger dragged on from there. */
    private var startY = 0f
    private val slop = ViewConfiguration.get(list.context).scaledTouchSlop
    private var scrolling = false
    private val location = IntArray(2)
    private val edge = list.context.dp(SCROLL_EDGE)
    private val step = list.context.dp(SCROLL_STEP)

    /** The finger's place in the list as it is laid out now. */
    private fun inList(): Pair<Float, Float> {
        list.getLocationOnScreen(location)
        return x - location[0] to y - location[1]
    }

    private val autoScroll = object : Runnable {
        override fun run() {
            val at = inList().second
            val by = if (at < edge && y < startY - slop) -step
                else if (at > list.height - edge && y > startY + slop) step else 0
            scrolling = gesture.active && by != 0 && list.canScrollVertically(by)
            if (!scrolling) return
            list.scrollBy(0, by)
            follow()
            list.postOnAnimation(this)
        }
    }

    /** The long press on [key], at [position], fired with the finger at [rawX], [rawY]. */
    fun begin(key: String, position: Int, rawX: Float, rawY: Float) {
        gesture.begin(key, position, rawX, rawY)
        pressing = true
        x = rawX
        y = rawY
        startY = rawY
        list.parent?.requestDisallowInterceptTouchEvent(true)
    }

    /** Ends the range; the finger may still be down. */
    fun stop() {
        gesture.end()
        scrolling = false
        list.removeCallbacks(autoScroll)
    }

    fun release() {
        stop()
        if (!pressing) return
        pressing = false
        released()
    }

    private fun follow() {
        val (inX, inY) = inList()
        val child = list.findChildViewUnder(inX.coerceIn(1f, list.width - 1f),
            inY.coerceIn(1f, list.height - 1f)) ?: return
        val to = list.getChildAdapterPosition(child)
        if (to != RecyclerView.NO_POSITION) reach(gesture, to)
    }

    private fun touch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                x = event.rawX
                y = event.rawY
                if (gesture.move(x, y)) {
                    follow()
                    if (!scrolling) autoScroll.run()
                }
            }
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
        }
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        if (!pressing) return false
        val moving = e.actionMasked == MotionEvent.ACTION_MOVE
        touch(e)
        return moving
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) = touch(e)

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
}
