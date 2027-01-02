package app.blitzfiles.design

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import app.blitzfiles.R
import app.blitzfiles.ops.Progress
import kotlin.math.abs

/** The progress wire: how high its view is, how thick it and its spark are, and its dot, dp. */
private const val PROGRESS_HIGH = 2 * ARC_REACH.toInt() + 4
private const val WIRE_WIDE = 3f
private const val SPARK_WIDE = 1.5f
private const val DOT_RADIUS = 3f
/** The button: its least width and how far its fill stands in, dp. */
private const val BUTTON_WIDE = 66
private const val BUTTON_INSET = 4
private const val ICON_SIDE = 20
/** How long a message stays, without and with something to press, before the system's say. */
private const val SHORT = 2500
private const val LONG = 5000
/** How soon to look again at one that may not leave yet. */
private const val AGAIN = 1000L

/** The one thing that can be done from a message. [plain] is words alone, as Cancel is. */
class MessageAction(val label: String, val plain: Boolean = false, val run: () -> Unit)

class Message(
    /** The same for as long as it is about the same thing, so that it isn't timed anew. */
    val key: Any,
    @param:DrawableRes val icon: Int,
    val text: String,
    val error: Boolean = false,
    val action: MessageAction? = null,
    /** A second thing to do, before [action]; only words. */
    val other: MessageAction? = null,
    /** Between 0 and 1, for something still going on. */
    val fraction: Float? = null,
    /** Leaves by itself. */
    val timed: Boolean = true,
    /** Can be swiped away. */
    val dismissible: Boolean = true,
    /** Told when it has left by time or by a swipe. */
    val gone: () -> Unit = {},
)

/**
 * The app's one message: a rounded bar that floats over the list and moves nothing. [status] is what operations say, and a [say]
 * covers it for a while.
 */
@SuppressLint("ViewConstructor")
class MessageView(private val activity: Activity) : FrameLayout(activity) {
    private val icon = ImageView(activity).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val words = activity.sheetText("", TextStyle.DETAIL_STRONG).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val bar = Progress()
    private val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(words, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, activity.dp(PROGRESS_HIGH)).apply {
            topMargin = activity.dp(Space.SMALL)
        })
    }
    private fun makeButton() = TextView(activity).apply {
        style(TextStyle.BUTTON)
        gravity = Gravity.CENTER
        minHeight = activity.dp(Space.TOUCH)
        minWidth = activity.dp(BUTTON_WIDE)
        maxLines = 1
        isFocusable = true
        asButton()
    }

    private val button = makeButton()
    /** Made when a message first has two things to do. */
    private var second: TextView? = null
    private val buttons = LinearLayout(activity).apply { addView(button) }

    private var status: Message? = null
    private var note: Message? = null
    private var shown: Message? = null
    private val leave = Runnable { expire() }
    /** Whether the button stands under the words, and how wide it is beside them. */
    private var under = false
    private var beside = 0

    /** Told the height the message covers, or 0. */
    var onCovers: (Int) -> Unit = {}

    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var downX = 0f
    private var dragging = false

    init {
        minimumHeight = activity.dp(Frame.MESSAGE)
        visibility = GONE
        addView(icon, LayoutParams(activity.dp(ICON_SIDE), activity.dp(ICON_SIDE), Gravity.CENTER_VERTICAL)
            )
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL).apply {
            topMargin = activity.dp(Space.TIGHT)
            bottomMargin = activity.dp(Space.TIGHT)
        })
        addView(buttons, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL or Gravity.END))
        words.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (shown?.dismissible == true) {
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
                }
            }

            override fun performAccessibilityAction(
                host: View, action: Int, args: android.os.Bundle?,
            ): Boolean {
                if (action != AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id) {
                    return super.performAccessibilityAction(host, action, args)
                }
                dismiss()
                return true
            }
        }
    }

    fun setStatus(message: Message?) {
        status = message
        render()
    }

    /** A passing word, such as why something couldn't be done. */
    fun say(text: CharSequence, @DrawableRes icon: Int = R.drawable.ic_info, action: MessageAction? = null) {
        note = Message(Any(), icon, text.toString(), action = action)
        render()
    }

    private fun render() {
        val next = note ?: status
        val before = shown
        shown = next
        if (next == null) {
            removeCallbacks(leave)
            if (visibility != GONE) {
                visibility = GONE
                onCovers(0)
            }
            return
        }
        showContent(next, before)
        showButton(button, next, before, false)
        if (next.other != null && second == null) {
            second = makeButton().also { buttons.addView(it, 0) }
        }
        second?.let { showButton(it, next, before, true) }
        arrange(next.action)
        appear(next, before)
    }

    private fun showContent(next: Message, before: Message?) {
        val ink = context.getColor(if (next.error) R.color.on_danger else R.color.ink)
        if (before == null || before.error != next.error) {
            background = if (next.error) context.rounded(R.color.danger, Radius.BAR)
                else context.rounded(R.color.surface_high, Radius.BAR, R.color.outline)
        }
        if (before?.icon != next.icon || before.error != next.error) {
            icon.setImageDrawable(context.icon(next.icon,
                if (next.error) R.color.on_danger else R.color.accent))
        }
        words.setTextColor(ink)
        if (words.text.toString() != next.text) words.text = next.text
        bar.visibility = if (next.fraction == null) GONE else VISIBLE
        next.fraction?.let { bar.fraction = it }
    }

    private fun showButton(button: TextView, next: Message, before: Message?, other: Boolean) {
        fun of(message: Message?) = if (other) message?.other else message?.action
        val action = of(next)
        button.visibility = if (action == null) GONE else VISIBLE
        // Kept if about the same thing, so that a tap isn't lost under a progress update.
        if (action != null && (before?.key !== next.key || of(before)?.label != action.label)) {
            button.text = action.label
            button.setTextColor(context.getColor(when {
                action.plain -> if (next.error) R.color.on_danger else R.color.accent
                next.error -> R.color.danger
                else -> R.color.on_accent
            }))
            button.background = if (action.plain) null else context.insetRounded(
                if (next.error) R.color.on_danger else R.color.accent, Radius.PILL,
                0, context.dp(BUTTON_INSET))
            button.foreground = context.pressRounded(Radius.PILL, 0, context.dp(BUTTON_INSET))
            // After the background, whose own padding would replace it.
            button.setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
            button.setOnClickListener { of(shown)?.run?.invoke() }
        }
    }

    /** Where the words, the icon and the button go. */
    private fun arrange(action: MessageAction?) {
        // The words stop short of the button, or it goes under them where there isn't room.
        var wide = 0
        var tall = 0
        if (action != null) {
            buttons.orientation = LinearLayout.HORIZONTAL
            buttons.gravity = Gravity.END
            buttons.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            // Two that don't fit side by side stand one over the other.
            if (shown?.other != null && buttons.measuredWidth > across()) {
                buttons.orientation = LinearLayout.VERTICAL
                buttons.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            }
            wide = buttons.measuredWidth
            tall = buttons.measuredHeight
        }
        buttons.visibility = if (action == null) GONE else VISIBLE
        // With large text the words take the whole width, three lines if need be.
        val large = resources.configuration.fontScale >= 1.5f
        words.maxLines = if (large) 3 else 2
        val below = action != null && (large || wide > context.listWidth() * 2 / 5)
        // With the button below, everything hangs from the top, and the icon beside the first
        // line: centring would push the words out over the top.
        stack(column, if (below) context.dp(Space.MID) else context.dp(Space.TIGHT), below)
        stack(icon, if (below) context.dp(Space.MID) +
            maxOf(0, (words.lineHeight - context.dp(ICON_SIDE)) / 2) else 0, below)
        val place = buttons.layoutParams as LayoutParams
        val gravity = (if (below) Gravity.BOTTOM else Gravity.CENTER_VERTICAL) or Gravity.END
        if (place.gravity != gravity) {
            place.gravity = gravity
            buttons.layoutParams = place
        }
        under = below
        beside = if (below) 0 else wide
        val foot = context.dp(Space.TIGHT) + if (below) tall else 0
        val params = column.layoutParams as LayoutParams
        if (params.bottomMargin != foot) {
            params.bottomMargin = foot
            column.layoutParams = params
        }
    }

    /** The room across the bar, inside its sides. */
    private fun across(): Int {
        val margins = (layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { it.leftMargin + it.rightMargin }
        val bar = if (width > 0) width else context.listWidth() - (margins ?: 0)
        return bar - context.dp(Space.SMALL) * 2
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        arrangeSides()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Sets the side margins of the icon, the words and the buttons. */
    private fun arrangeSides() {
        val side = context.dp(ICON_SIDE)
        val iconStart = context.dp(Space.EDGE)
        val buttonEnd = context.dp(Space.SMALL)
        val wordsEnd = if (beside > 0) buttonEnd + beside else context.dp(Space.EDGE)
        margins(icon, iconStart, 0)
        margins(column, iconStart + side + context.dp(Space.MID), wordsEnd)
        if (buttons.visibility != GONE) margins(buttons, 0, buttonEnd)
    }

    private fun margins(view: View, start: Int, end: Int): Boolean {
        val params = view.layoutParams as LayoutParams
        if (params.marginStart == start && params.marginEnd == end) return false
        params.marginStart = start
        params.marginEnd = end
        view.layoutParams = params
        return true
    }

    private fun appear(next: Message, before: Message?) {
        invalidate()
        val appears = visibility != VISIBLE
        visibility = VISIBLE
        if (appears || before?.key !== next.key) {
            translationX = 0f
            alpha = 1f
            Motion.track("note", Motion.SMALL)
            Motion.enter(this, false, context.dp(Motion.MESSAGE_RISE).toFloat(), Motion.SMALL)
            removeCallbacks(leave)
            if (next.timed) postDelayed(leave, stays(next).toLong())
        }
    }

    private fun stack(view: View, top: Int, below: Boolean) {
        val params = view.layoutParams as LayoutParams
        val gravity = if (below) Gravity.TOP else Gravity.CENTER_VERTICAL
        if (params.gravity == gravity && params.topMargin == top) return
        params.gravity = gravity
        params.topMargin = top
        view.layoutParams = params
    }

    private fun stays(message: Message): Int {
        var flags = AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_ICONS
        if (message.action != null) flags = flags or AccessibilityManager.FLAG_CONTENT_CONTROLS
        return context.getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(if (message.action == null) SHORT else LONG, flags)
    }

    private fun expire() {
        // Not while its button has the focus or a finger is on it, nor while nobody can see it.
        if (listOfNotNull(button, second).any {
                it.isFocused || it.isAccessibilityFocused || it.isPressed } || dragging ||
            !activity.hasWindowFocus()) {
            postDelayed(leave, AGAIN)
            return
        }
        dismiss()
    }

    private fun dismiss() {
        val open = shown ?: return
        if (note === open) note = null else status = null
        open.gone()
        render()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        onCovers(h + context.dp(Space.SMALL))
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // The same size as last time brings no size change.
        if (changedView === this && visibility == VISIBLE && height > 0) {
            onCovers(height + context.dp(Space.SMALL))
        }
    }

    private fun drags(event: MotionEvent) =
        shown?.dismissible == true && abs(event.rawX - downX) > slop

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.rawX
            dragging = false
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE && drags(event)) dragging = true
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> downX = event.rawX
            MotionEvent.ACTION_MOVE -> {
                if (drags(event)) dragging = true
                if (dragging) {
                    translationX = event.rawX - downX
                    alpha = 1 - minOf(1f, abs(translationX) / width)
                }
            }
            // A tap on the words sends it away, as a swipe does.
            MotionEvent.ACTION_UP -> if (!dragging && shown?.dismissible == true) dismiss()
                else if (dragging) {
                    dragging = false
                    val far = abs(translationX) > width / 3f
                    translationX = 0f
                    alpha = 1f
                    if (far) dismiss()
                }
            MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                translationX = 0f
                alpha = 1f
            }
        }
        // A touch on the message is not one on the list under it.
        return true
    }

    /** A wire with the [crackle] at its head, which moves only as the work does. */
    private inner class Progress : View(activity) {
        private val density = resources.displayMetrics.density
        private val track = wire(R.color.outline, WIRE_WIDE)
        private val done = wire(R.color.accent, WIRE_WIDE)
        private val spark = wire(R.color.accent, SPARK_WIDE)
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent) }
        private val arc = Path()
        var fraction = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                contentDescription = context.getString(R.string.progress)
                invalidate()
            }

        private fun wire(@ColorRes color: Int, wide: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = context.getColor(color)
            style = Paint.Style.STROKE
            strokeWidth = wide * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            val middle = height / 2f
            val inset = DOT_RADIUS * density
            canvas.drawLine(inset, middle, width - inset, middle, track)
            val head = inset + (width - 2 * inset) * fraction
            val from = head - ARC_LONG * density
            // Too little done yet for the crackle: the dot alone leads.
            if (from > inset) {
                canvas.drawLine(inset, middle, from, middle, done)
                arc.rewind()
                arc.crackle(from, middle, density)
                canvas.drawPath(arc, spark)
            } else {
                canvas.drawLine(inset, middle, head, middle, done)
            }
            canvas.drawCircle(head, middle, DOT_RADIUS * density, dot)
        }
    }
}
