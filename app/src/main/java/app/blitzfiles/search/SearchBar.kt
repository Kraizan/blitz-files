package app.blitzfiles.search

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import app.blitzfiles.R
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Motion
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.pressSlant
import app.blitzfiles.design.slanted

/** Around an icon in its square, dp, which draws it at 20dp in 48. */
private const val ICON_PAD = 14

/**
 * The search field: one rounded shape holding the search icon, the text and, while there is
 * something to leave, a clear button. It looks the same on every screen. The button empties the
 * field; on an empty one it leaves search.
 */
@SuppressLint("ViewConstructor")
class SearchBar(context: Context, private val field: EditText, private val onLeave: () -> Unit) :
    FrameLayout(context) {
    private val size = context.dp(Space.TOUCH)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.field)
    }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.press) }
    private val shape = Path()
    private val cut = context.dp(Style.FIELD_CUT).toFloat()
    private var tinted = false
    private var searching = false
    private var hasText = false

    private val clear: ImageButton = context.iconButton(R.drawable.ic_close, R.string.clear_search) {
        if (field.text.isEmpty()) onLeave() else field.text.clear()
    }

    init {
        setWillNotDraw(false)
        // A picture, not a control: a touch on it is a touch on the field.
        val icon = ImageView(context).apply {
            setImageDrawable(context.icon(R.drawable.ic_search, R.color.ink_soft))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // Drawn at 20dp in a 48dp square.
        // The field's own lean, so that a press on the button stops at the field's slanted edge.
        val lean = cut * size / context.dp(Frame.FIELD_HIGH)
        clear.background = context.pressSlant(lean, lean)
        for (view in arrayOf(icon, clear)) {
            view.scaleType = ImageView.ScaleType.FIT_CENTER
            val room = context.dp(ICON_PAD)
            view.setPadding(room, room, room, room)
        }
        field.background = null
        field.setPaddingRelative(size, context.dp(Space.SMALL), size, context.dp(Space.SMALL))
        field.minHeight = context.dp(Frame.FIELD_HIGH)
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL))
        addView(icon, LayoutParams(size, size, Gravity.CENTER_VERTICAL or Gravity.START))
        addView(clear, LayoutParams(size, size, Gravity.CENTER_VERTICAL or Gravity.END))
        clear.visibility = View.GONE
    }

    fun setSearching(next: Boolean) {
        if (next == searching) return
        searching = next
        Motion.track(if (next) "searchOpen" else "searchClose", Motion.SEARCH)
        tinted = false
        showClear()
        invalidate()
    }

    fun setHasText(has: Boolean) {
        if (has == hasText) return
        hasText = has
        showClear()
    }

    private fun showClear() {
        clear.contentDescription =
            context.getString(if (hasText) R.string.clear_search else R.string.close_search)
        val visibility = if (searching || hasText) View.VISIBLE else View.GONE
        if (clear.visibility == visibility) return
        clear.visibility = visibility
        if (visibility != View.VISIBLE) return
        Motion.track("clear", Motion.SMALL)
        clear.animate().cancel()
        clear.scaleX = if (Motion.on) Motion.CLEAR_FROM else 1f
        clear.scaleY = clear.scaleX
        clear.animate().scaleX(1f).scaleY(1f).setDuration(Motion.SMALL)
            .setInterpolator(Motion.ease).start()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        val over = event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        if (down && !searching || over) {
            tinted = down
            invalidate()
        }
        return false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shape.slanted(0f, 0f, w.toFloat(), h.toFloat(), 0f, cut)
        // In a taller field the edge is already aside where the button starts.
        clear.translationX =
            if (layoutDirection == LAYOUT_DIRECTION_RTL) 0f else -cut * (h - size) / 2 / h
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, fill)
        if (tinted) canvas.drawPath(shape, tint)
    }
}
