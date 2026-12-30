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
import androidx.annotation.DrawableRes
import app.blitzfiles.R
import app.blitzfiles.ops.Progress
import kotlin.math.abs

/** The progress bar's height, dp. */
private const val PROGRESS_HIGH = 4
/** The button: its least width, its cuts and how far its fill stands in, dp. */
private const val BUTTON_WIDE = 66
private const val BUTTON_CUT = 10
private const val BUTTON_INSET = 4
private const val ICON_SIDE = 20
/** Where the words start, dp. */
private const val WORDS_START = 48

/** How long a message stays, without and with something to press, before the system's say. */
private const val SHORT = 4000
private const val LONG = 8000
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
 * The app's one message: a bar over the list, with the search field's left edge, width and
 * slant. It lies over the list and moves nothing. [status] is what operations say, and a [say]
 * covers it for a while.
 */
@SuppressLint("ViewConstructor")
class MessageView(private val activity: Activity) : FrameLayout(activity) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()

    private val icon = ImageView(activity).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val words = activity.sheetText("", Style.DETAIL, Style.DETAIL_LINE, face = Style.MEDIUM).apply {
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
    private val button = TextView(activity).apply {
        textSize = Style.SECONDARY
        typeface = Style.BOLD
        gravity = Gravity.CENTER
        minHeight = activity.dp(Space.TOUCH)
        minWidth = activity.dp(BUTTON_WIDE)
        maxLines = 1
        isFocusable = true
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
    }

    private var status: Message? = null
    private var note: Message? = null
    private var shown: Message? = null
    private val leave = Runnable { expire() }

    /** Told the height the message covers, or 0. */
    var onCovers: (Int) -> Unit = {}

    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var downX = 0f
    private var dragging = false

    init {
        setWillNotDraw(false)
        minimumHeight = activity.dp(Frame.MESSAGE)
        visibility = GONE
        addView(icon, LayoutParams(activity.dp(ICON_SIDE), activity.dp(ICON_SIDE), Gravity.CENTER_VERTICAL)
            .apply { marginStart = activity.dp(Space.EDGE) })
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL).apply {
            marginStart = activity.dp(WORDS_START)
            topMargin = activity.dp(Space.TIGHT)
            bottomMargin = activity.dp(Space.TIGHT)
        })
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = activity.dp(Space.SMALL) })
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
    fun say(text: CharSequence, @DrawableRes icon: Int = R.drawable.ic_info) {
        note = Message(Any(), icon, text.toString())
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
        showButton(next, before)
        arrange(next.action)
        appear(next, before)
    }

    private fun showContent(next: Message, before: Message?) {
        val ink = context.getColor(if (next.error) R.color.on_danger else R.color.on_message)
        fill.color = context.getColor(if (next.error) R.color.danger else R.color.ink)
        if (before?.icon != next.icon || before.error != next.error) {
            icon.setImageDrawable(context.icon(next.icon,
                if (next.error) R.color.on_danger else R.color.on_message))
        }
        words.setTextColor(ink)
        if (words.text.toString() != next.text) words.text = next.text
        bar.visibility = if (next.fraction == null) GONE else VISIBLE
        next.fraction?.let { bar.fraction = it }
    }

    private fun showButton(next: Message, before: Message?) {
        val action = next.action
        button.visibility = if (action == null) GONE else VISIBLE
        // Kept if about the same thing, so that a tap isn't lost under a progress update.
        if (action != null && (before?.key !== next.key || before.action?.label != action.label)) {
            button.text = action.label
            button.setTextColor(context.getColor(when {
                action.plain -> if (next.error) R.color.on_danger else R.color.on_message
                next.error -> R.color.danger
                else -> R.color.on_spark
            }))
            button.background = if (action.plain) null else Slant(
                context.getColor(if (next.error) R.color.on_danger else R.color.spark),
                context.dp(BUTTON_CUT).toFloat(), context.dp(BUTTON_CUT).toFloat(),
                context.dp(BUTTON_INSET))
            button.foreground = context.pressSlant(
                context.dp(BUTTON_CUT).toFloat(), context.dp(BUTTON_CUT).toFloat(),
                context.dp(BUTTON_INSET))
            // After the background, whose own padding would replace it.
            button.setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
            button.setOnClickListener { shown?.action?.run?.invoke() }
        }
    }

    /** Where the words, the icon and the button go. */
    private fun arrange(action: MessageAction?) {
        // The words stop short of the button, or it goes under them where there isn't room.
        var wide = 0
        var tall = 0
        if (action != null) {
            button.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            wide = button.measuredWidth
            tall = button.measuredHeight
        }
        // With large text the words take the whole width, three lines if need be.
        val large = resources.configuration.fontScale >= 1.5f
        words.maxLines = if (large) 3 else 2
        val below = action != null && (large || wide > context.listWidth() * 2 / 5)
        // With the button below, everything hangs from the top, and the icon beside the first
        // line: centring would push the words out over the top.
        stack(column, if (below) context.dp(Space.MID) else context.dp(Space.TIGHT), below)
        stack(icon, if (below) context.dp(Space.MID) +
            maxOf(0, (words.lineHeight - context.dp(ICON_SIDE)) / 2) else 0, below)
        val place = button.layoutParams as LayoutParams
        val gravity = (if (below) Gravity.BOTTOM else Gravity.CENTER_VERTICAL) or Gravity.END
        if (place.gravity != gravity) {
            place.gravity = gravity
            button.layoutParams = place
        }
        val end = context.dp(if (action == null || below) Space.EDGE else Space.SMALL) + if (below) 0 else wide
        val foot = context.dp(Space.TIGHT) + if (below) tall else 0
        val params = column.layoutParams as LayoutParams
        if (params.marginEnd != end || params.bottomMargin != foot) {
            params.marginEnd = end
            params.bottomMargin = foot
            column.layoutParams = params
        }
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
        if (button.isFocused || button.isAccessibilityFocused || button.isPressed || dragging ||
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
        // The search field's slant, carried down a taller box.
        val cut = h * context.dp(Style.FIELD_CUT).toFloat() / context.dp(Frame.FIELD_HIGH)
        shape.slanted(0f, 0f, w.toFloat(), h.toFloat(), 0f, cut)
        onCovers(h + context.dp(Space.SMALL))
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // The same size as last time brings no size change.
        if (changedView === this && visibility == VISIBLE && height > 0) {
            onCovers(height + context.dp(Space.SMALL))
        }
    }

    override fun onDraw(canvas: Canvas) = canvas.drawPath(shape, fill)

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
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                val far = abs(translationX) > width / 3f
                translationX = 0f
                alpha = 1f
                if (far && event.actionMasked == MotionEvent.ACTION_UP) dismiss()
            }
        }
        // A touch on the message is not one on the list under it.
        return true
    }

    private inner class Progress : View(activity) {
        private val track = Paint().apply { color = context.getColor(R.color.message_track) }
        private val done = Paint().apply { color = context.getColor(R.color.message_progress) }
        var fraction = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                contentDescription = context.getString(R.string.progress)
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), track)
            canvas.drawRect(0f, 0f, width * fraction, height.toFloat(), done)
        }
    }
}
