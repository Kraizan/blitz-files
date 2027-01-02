package app.blitzfiles.home

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextUtils
import android.view.accessibility.AccessibilityNodeInfo
import app.blitzfiles.R
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.markText
import app.blitzfiles.core.originName
import app.blitzfiles.design.Radius
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TapView
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.lineHeight
import app.blitzfiles.design.pressRounded
import app.blitzfiles.design.textPaint
import app.blitzfiles.preview.PictureHolder
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.Thumbnails
import app.blitzfiles.view.Box


/** A recent file: its picture or extension, its name, and where it came from. */
@SuppressLint("ViewConstructor")
internal class RecentThumb(
    context: Context, private val names: Array<String>, private val root: String,
) : TapView(context), PictureHolder {
    var path = ""
        private set
    private var kind = ICON_FILE
    private var thumb: Thumbnails.Thumb? = null
    override val held get() = thumb
    private var request: Thumbnails.Want? = null
    private val name = context.textPaint(TextStyle.LABEL, R.color.ink)
    private val from = context.textPaint(TextStyle.LABEL).apply {
        textSize = textSize * Style.TINY / Style.SMALL
    }
    private val mark = context.textPaint(TextStyle.BUTTON, R.color.ink_soft).apply {
        textAlign = Paint.Align.CENTER
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.surface_high)
    }
    private val round = context.dp(Radius.TILE).toFloat()
    private val shape = Path()
    private var wide = 0
    private var picture = 0
    private var shortName = ""
    private var source = ""
    private var letters: String? = null

    init {
        isLongClickable = true
        foreground = context.pressRounded(Radius.TILE)
    }

    private val pictured get() = kind == ICON_IMAGE || kind == ICON_VIDEO || kind == ICON_PDF

    /** The card's width and its picture's height, pixels. */
    fun size(width: Int, height: Int) {
        if (width == wide && height == picture) return
        wide = width
        picture = height
        shape.rewind()
        shape.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), round, round,
            Path.Direction.CW)
        cancel()
        thumb = null
        words()
        requestLayout()
    }

    private fun words() {
        val full = path.substringAfterLast('/')
        shortName = TextUtils.ellipsize(
            full, name, wide.toFloat(), TextUtils.TruncateAt.MIDDLE).toString()
        // A path's two ends say the most.
        source = TextUtils.ellipsize(context.originName(path, root), from, wide.toFloat(),
            TextUtils.TruncateAt.MIDDLE).toString()
    }

    fun show(next: String) {
        if (next == path) return
        cancel()
        path = next
        val full = next.substringAfterLast('/')
        kind = iconFor(full)
        letters = markText(full)
        thumb = if (pictured) Thumbnails.cached(next, -1, wide, picture)
            ?.takeIf { it.bitmap != null } else null
        words()
        contentDescription =
            full + ", " + names[kind] + ", " + context.originName(next, root)
        invalidate()
    }

    fun pictureBox(): Box {
        val at = IntArray(2)
        getLocationInWindow(at)
        return Box(at[0].toFloat(), at[1].toFloat(), wide.toFloat(), picture.toFloat())
    }

    fun requestThumbnail() {
        if (!pictured || thumb?.soft == false || request != null || path.isEmpty()) return
        val wanted = path
        val known = Thumbnails.cached(wanted, -1, wide, picture)
        if (known?.soft == false) {
            thumb = known.takeIf { it.bitmap != null }
            invalidate()
            return
        }
        request = Thumbnails.load(wanted, kind == ICON_VIDEO, wide, picture) {
            if (path == wanted) {
                // Held until the sharp one, so that it can still be cancelled.
                if (!it.soft) request = null
                thumb = it.takeIf { made -> made.bitmap != null }
                invalidate()
            }
        }
    }

    fun cancel() {
        request?.let(Thumbnails::cancel)
        request = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(wide, picture + context.dp(Space.TIGHT) + name.lineHeight + from.lineHeight)

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    private val sheet = context.icon(R.drawable.ic_document, R.color.ink_soft)

    override fun onDraw(canvas: Canvas) {
        val shown = thumb
        val bitmap = shown?.bitmap
        if (bitmap != null) {
            canvas.save()
            canvas.clipPath(shape)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            if (shown.video) PlayMark.draw(canvas, 0f, 0f, bitmap.width, bitmap.height)
            canvas.restore()
        } else {
            canvas.drawPath(shape, fill)
            val text = letters
            if (text == null) {
                val side = context.dp(Style.ICON)
                sheet.setBounds((wide - side) / 2, (picture - side) / 2, (wide + side) / 2,
                    (picture + side) / 2)
                sheet.draw(canvas)
            } else {
                canvas.drawText(text, wide / 2f, (picture - mark.ascent() - mark.descent()) / 2, mark)
            }
        }
        var y = picture + context.dp(Space.TIGHT) - name.ascent()
        canvas.drawText(shortName, 0f, y, name)
        y += name.descent() - from.ascent()
        canvas.drawText(source, 0f, y, from)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.open)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(R.string.select)))
    }
}
