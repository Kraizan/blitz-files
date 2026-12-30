package app.blitzfiles.favourites

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import app.blitzfiles.R
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TapView
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.drawFolder
import app.blitzfiles.design.icon
import app.blitzfiles.design.pressShape
import app.blitzfiles.design.spPx
import kotlin.math.ceil

private const val ICON = 20
/** The longest a name is before its middle is left out, dp. */
private const val LONGEST_NAME = 180

/** A favourite: what kind it is and its name, on a tile with its corner cut. */
@SuppressLint("ViewConstructor")
private class Chip(context: Context, val favourite: Favourite) : TapView(context) {
    private val name = String(nameIn(favourite.path), Charsets.UTF_8)
    private val kind = if (favourite.folder) ICON_FOLDER else iconFor(name)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.spPx(Style.SMALL)
        typeface = Style.MEDIUM
        color = context.getColor(R.color.ink)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.tile) }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(Tone.of(kind).mark)
    }
    private val shape = Path()
    private val folder = Path()
    private val shown = TextUtils.ellipsize(
        name, text, context.dp(LONGEST_NAME).toFloat(), TextUtils.TruncateAt.MIDDLE).toString()

    init {
        isLongClickable = true
        contentDescription = name + ", " +
            resources.getStringArray(R.array.type_names)[kind]
        foreground = context.pressShape { w, h -> cornered(w, h) }
    }

    private fun Path.cornered(wide: Float, tall: Float) {
        val cut = context.dp(Style.CORNER).toFloat()
        rewind()
        moveTo(0f, 0f)
        lineTo(wide - cut, 0f)
        lineTo(wide, minOf(context.dp(Style.CORNER_HIGH).toFloat(), tall))
        lineTo(wide, tall)
        lineTo(0f, tall)
        close()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(
        context.dp(Space.MID * 2 + ICON + Space.SMALL) + ceil(text.measureText(shown)).toInt(),
        maxOf(context.dp(Space.TOUCH),
            ceil(text.fontSpacing).toInt() + context.dp(Space.MID)))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) =
        shape.cornered(w.toFloat(), h.toFloat())

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, fill)
        val side = context.dp(ICON)
        val left = context.dp(Space.MID)
        val top = (height - side) / 2
        if (favourite.folder) {
            drawFolder(canvas, folder, mark, left.toFloat(), top + side * 0.1f,
                side.toFloat(), side * 0.8f)
        } else {
            val id = when (kind) {
                ICON_IMAGE -> R.drawable.ic_image
                ICON_VIDEO -> R.drawable.ic_video
                ICON_AUDIO -> R.drawable.ic_audio
                else -> R.drawable.ic_document
            }
            context.icon(id, Tone.of(kind).mark).apply {
                setBounds(left, top, left + side, top + side)
            }.draw(canvas)
        }
        canvas.drawText(shown, (left + side + context.dp(Space.SMALL)).toFloat(),
            height / 2f - (text.ascent() + text.descent()) / 2, text)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.open)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_LONG_CLICK,
            context.getString(R.string.remove_from_favourites)))
    }
}

/** Home's row of favourites, scrolling sideways. Holding one asks to remove it. */
class FavouritesRow(
    private val context: Context,
    private val onOpen: (Favourite) -> Unit,
    private val onHold: (Favourite) -> Unit,
    private val onPress: (Favourite) -> Unit,
    private val onPressAbort: () -> Unit,
) {
    private val row = LinearLayout(context).apply {
        setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
    }

    val view = HorizontalScrollView(context).apply {
        contentDescription = context.getString(R.string.favourites)
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
        addView(row)
    }

    private var all = emptyList<Favourite>()

    val empty get() = all.isEmpty()

    /** Whether anything changed. */
    fun show(next: List<Favourite>): Boolean {
        if (next.size == all.size && next.indices.all {
                next[it].folder == all[it].folder && next[it].path.contentEquals(all[it].path)
            }) return false
        all = next
        row.removeAllViews()
        for (favourite in next) {
            val chip = Chip(context, favourite)
            chip.setOnClickListener { onOpen(favourite) }
            chip.setOnLongClickListener {
                onHold(favourite)
                true
            }
            // A folder's listing starts as the finger goes down.
            if (favourite.folder) {
                chip.onDown = { onPress(favourite) }
                chip.onAbort = onPressAbort
            }
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = context.dp(Space.SMALL) })
        }
        return true
    }
}
