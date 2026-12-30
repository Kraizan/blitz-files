package app.blitzfiles.view.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import app.blitzfiles.R
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.markText
import app.blitzfiles.design.Fonts
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.slanted

/** The most of the screen's height the large cover takes. */
private const val COVER_SHARE = 0.38f
/** Below this side the cover is the mini player's: smaller letters, no cut. */
private const val SMALL_SIDE = 64
/** The mark's share of the side. */
private const val MARK_SHARE = 0.28f
/** All the buttons in one row, the least the cover shrinks to, and the speed on its own, dp. */
private const val ROW_WIDE = 400
private const val COVER_LEAST = 96
private const val SPEED_WIDE = 64

/**
 * The cover art, or the audio type's colour with the extension mark; large, with the lightning's cut
 * corner. As tall as it is told, or a square that fits.
 */
class CoverView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(Tone.of(ICON_AUDIO).fill)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(Tone.of(ICON_AUDIO).on)
        textAlign = Paint.Align.CENTER
    }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shape = Path()
    private val box = RectF()
    private var mark = ""
    private var art: Bitmap? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(name: String, cover: Bitmap?) {
        mark = markText(name).orEmpty()
        ink.typeface = Fonts.face(context, mark)
        art = cover
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
            MeasureSpec.getSize(heightMeasureSpec)
        else minOf(width, (resources.displayMetrics.heightPixels * COVER_SHARE).toInt())
        setMeasuredDimension(width, height)
    }

    /** Fills its box: the picture is cut from its middle. */
    override fun onDraw(canvas: Canvas) {
        val side = minOf(width, height).toFloat()
        val large = side > context.dp(SMALL_SIDE)
        val cut = if (large) context.dp(Frame.PREVIEW_CUT).toFloat() else 0f
        shape.slanted(0f, 0f, width.toFloat(), height.toFloat(), 0f, cut)
        val cover = art
        if (cover == null) {
            canvas.drawPath(shape, fill)
            ink.textSize = side * MARK_SHARE
            canvas.drawText(mark, width / 2f, height / 2f - (ink.ascent() + ink.descent()) / 2, ink)
            return
        }
        canvas.save()
        canvas.clipPath(shape)
        val scale = maxOf(width.toFloat() / cover.width, height.toFloat() / cover.height)
        val wide = cover.width * scale
        val high = cover.height * scale
        box.set(width / 2f - wide / 2, height / 2f - high / 2,
            width / 2f + wide / 2, height / 2f + high / 2)
        canvas.drawBitmap(cover, null, box, picture)
        canvas.restore()
    }
}

/** The mini player's line: how far it is, only to look at. */
@OptIn(UnstableApi::class)
class LineBar(context: Context, attrs: AttributeSet?) : DefaultTimeBar(context, attrs) {
    init {
        isFocusable = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

/**
 * The cover over the controls, or, with the phone on its side, to their left and as tall as
 * they are. On its side the screen is low, so the skips and the speed join the main row and the
 * title keeps to one line.
 */
class SidesLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private var sides = false

    override fun onFinishInflate() {
        super.onFinishInflate()
        turn(resources.configuration)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        turn(newConfig)
    }

    private fun turn(config: Configuration) {
        val next = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        orientation = if (next) HORIZONTAL else VERTICAL
        val cover = findViewById<View>(R.id.player_cover)
        val controls = getChildAt(1)
        cover.layoutParams = if (next)
            LayoutParams(0, LayoutParams.MATCH_PARENT).apply { marginEnd = context.dp(Space.EDGE) }
        else LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        controls.layoutParams = if (next) LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            else LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        findViewById<TextView>(R.id.player_title).apply {
            maxLines = if (next) 1 else 2
            setPadding(0, if (next) 0 else context.dp(Space.MID), 0, 0)
        }
        if (next != sides) move(next)
        sides = next
    }

    /** Back 10 s, the speed and on 10 s: into the main row, or back into their own. */
    private fun move(toMain: Boolean) {
        val main = findViewById<ViewGroup>(R.id.player_main)
        val more = findViewById<ViewGroup>(R.id.player_more)
        val back = findViewById<View>(androidx.media3.ui.R.id.exo_rew)
        val speed = findViewById<TextView>(R.id.player_speed)
        val on = findViewById<View>(androidx.media3.ui.R.id.exo_ffwd)
        for (view in listOf(back, speed, on)) (view.parent as ViewGroup).removeView(view)
        if (toMain) {
            val play = { main.indexOfChild(main.findViewById(androidx.media3.ui.R.id.exo_play_pause)) }
            main.addView(back, play())
            main.addView(on, play() + 1)
            main.addView(speed)
        } else {
            for (view in listOf(back, speed, on)) more.addView(view)
        }
        more.visibility = if (toMain) GONE else VISIBLE
        speed.minWidth = context.dp(if (toMain) Space.TOUCH else SPEED_WIDE)
        (speed.layoutParams as LayoutParams).apply {
            marginStart = if (toMain) 0 else context.dp(Space.EDGE)
            marginEnd = marginStart
        }
    }

    /** On its side the cover takes what the row of buttons leaves, at most a third. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (orientation == HORIZONTAL) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val left = width - context.dp(Space.EDGE) - context.dp(ROW_WIDE)
            findViewById<View>(R.id.player_cover).layoutParams.width =
                minOf(width / 3, maxOf(context.dp(COVER_LEAST), left))
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
