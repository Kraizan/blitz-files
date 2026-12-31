package app.blitzfiles.design

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.util.StateSet
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.Px
import androidx.annotation.StringRes
import app.blitzfiles.R
import app.blitzfiles.core.Work

@Px
fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun Context.icon(@DrawableRes id: Int, @ColorRes color: Int): Drawable =
    getDrawable(id)!!.mutate().apply { setTint(getColor(color)) }

fun Context.tintedIcon(@DrawableRes id: Int): Drawable = icon(id, R.color.ink)

/**
 * The tint of a press, shaped like what is pressed: held in from the sides by [insetX] and from
 * the top and bottom by [insetY], in pixels.
 */
fun Context.pressTint(@Px insetX: Int = 0, @Px insetY: Int = 0): Drawable = whilePressed(
    InsetDrawable(ColorDrawable(getColor(R.color.press)), insetX, insetY, insetX, insetY))

/** The tint of a press on what isn't a box: [outline] draws it for a width and height. */
fun Context.pressShape(outline: Path.(Float, Float) -> Unit): Drawable =
    whilePressed(Outlined(getColor(R.color.press), outline))

/** [pressShape] for a [Slant] with the same cuts and inset. */
fun Context.pressSlant(left: Float, right: Float, @Px insetY: Int = 0): Drawable =
    pressShape { w, h -> slanted(0f, insetY.toFloat(), w, h - insetY, left, right) }

/** A button's slanted fill, both ends [cut] dp aside, and a press in the same shape. */
fun View.slantFill(@ColorRes color: Int, cut: Int) {
    val lean = context.dp(cut).toFloat()
    background = Slant(context.getColor(color), lean, lean)
    foreground = context.pressSlant(lean, lean)
}

/** How far under the baseline a line of words with descenders is seen. */
fun Paint.descender() = Rect().also { getTextBounds("gpy", 0, 3, it) }.bottom

/**
 * Pads the foot of one-line or wrapped text so that what follows stands [gap] dp under its ink:
 * the font keeps room under the baseline, which is part of the gap. Set after size and face.
 */
fun TextView.gapUnder(gap: Int) = setPadding(paddingLeft, paddingTop, paddingRight,
    context.dp(gap) - (paint.fontMetricsInt.bottom - paint.descender()))

private fun whilePressed(tint: Drawable): Drawable =
    StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), tint)
        addState(StateSet.WILD_CARD, ColorDrawable(0))
        // There at once, and fades when the finger lifts.
        setExitFadeDuration(if (Motion.on) Motion.PRESS_OUT else 0)
    }

fun Context.iconButton(
    @DrawableRes icon: Int, @StringRes description: Int, onClick: () -> Unit) = ImageButton(this).apply {
    setImageDrawable(tintedIcon(icon))
    contentDescription = getString(description)
    background = pressTint()
    scaleType = ImageView.ScaleType.CENTER
    setOnClickListener { onClick() }
}

/**
 * Calls [action] on the main thread once the next frame of this view's window has been committed,
 * with the [android.os.SystemClock.elapsedRealtimeNanos] of the commit. Call it straight after
 * changing what the view shows: that change is then part of the frame.
 */
fun View.onNextFrameCommitted(action: (committedAt: Long) -> Unit) {
    fun register() {
        viewTreeObserver.registerFrameCommitCallback(Runnable {
            val now = android.os.SystemClock.elapsedRealtimeNanos()
            Work.main.post { action(now) }
        })
        invalidate()
    }
    if (isAttachedToWindow) {
        register()
        return
    }
    // Before attachment the observer is a temporary one that drops frame callbacks.
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            removeOnAttachStateChangeListener(this)
            register()
        }

        override fun onViewDetachedFromWindow(v: View) {}
    })
}

/**
 * [onNextFrameCommitted] that also says when that frame, already laid out, began to be drawn: the
 * time before it is waiting for the frame, and the time after it drawing.
 */
fun View.onNextFrameTimed(action: (drawStart: Long, committedAt: Long) -> Unit) {
    var drawStart = 0L
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            viewTreeObserver.removeOnPreDrawListener(this)
            drawStart = android.os.SystemClock.elapsedRealtimeNanos()
            return true
        }
    })
    onNextFrameCommitted { action(drawStart, it) }
}

/** Counts its layout passes, for the folder log line. */
@android.annotation.SuppressLint("ViewConstructor")
class CountingFrame(context: Context) : android.widget.FrameLayout(context) {
    var passes = 0
        private set

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        passes++
        super.onLayout(changed, left, top, right, bottom)
    }
}

/**
 * How many frames the window draws from a tap until the one with its result, that one included,
 * and how many times it is laid out. 1 frame means the result was in the first one.
 */
class FrameWatch(private val root: CountingFrame) : ViewTreeObserver.OnDrawListener {
    private val before = root.passes
    private var drawn = 0
    var frames = 0
        private set
    var passes = 0
        private set

    init {
        root.viewTreeObserver.addOnDrawListener(this)
    }

    override fun onDraw() {
        drawn++
    }

    /** Call once the result is in the views: the next frame is the one that has it. */
    fun arrived() {
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                frames = drawn + 1
                passes = root.passes - before
                stop()
                return true
            }
        })
    }

    fun stop() = root.viewTreeObserver.removeOnDrawListener(this)
}

/** The window's width in pixels, as its configuration has it. */
fun Context.windowWidth() = dp(resources.configuration.screenWidthDp)

/** How wide a list is: the window, until lists stop growing. */
fun Context.listWidth() = dp(minOf(resources.configuration.screenWidthDp, Space.WIDEST))
