package app.blitzfiles.browse

import app.blitzfiles.core.Volumes
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressTint

private const val SLASH = '/'.code.toByte()

/**
 * Where a folder is: `Internal storage › Download › Work`. Each part is a target. It scrolls
 * sideways and starts at its end. The views are reused from folder to folder.
 */
@SuppressLint("ViewConstructor")
class PathLine(context: Context, private val onPart: (dir: ByteArray, current: Boolean) -> Unit) :
    HorizontalScrollView(context) {
    private val row = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(Space.SMALL), 0, context.dp(Space.SMALL), 0)
    }
    private var shown: ByteArray? = null
    private var shownFirst = ""
    private var toEnd = false

    init {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }

    /** How far down the parts' words stand: low in a target that reaches up, or in its middle. */
    private var baselineAt = 0

    fun setBaseline(at: Int) {
        if (at == baselineAt) return
        baselineAt = at
        for (i in 0 until row.childCount) lower(row.getChildAt(i) as TextView)
    }

    /** Centred words move down by half of what is padded above them. */
    private fun lower(view: TextView) {
        val metrics = view.paint.fontMetricsInt
        val centred = (context.dp(Space.TOUCH) - metrics.ascent - metrics.descent) / 2
        val down = if (baselineAt == 0) 0 else 2 * (baselineAt - centred)
        view.setPadding(view.paddingLeft, maxOf(0, down), view.paddingRight, maxOf(0, -down))
    }

    fun show(root: ByteArray, dir: ByteArray) {
        // A volume's name may arrive after its folder does.
        val first = Volumes.at(root)?.label ?: context.getString(R.string.internal_storage)
        if (dir.contentEquals(shown) && first == shownFirst) return
        shown = dir
        shownFirst = first
        // Where each part of the path ends.
        val ends = ArrayList<Int>()
        ends.add(minOf(root.size, dir.size))
        for (i in root.size + 1 until dir.size) if (dir[i] == SLASH) ends.add(i)
        if (dir.size > root.size) ends.add(dir.size)
        var start = 0
        ends.forEachIndexed { i, end ->
            if (i > 0) separator(i * 2 - 1).visibility = View.VISIBLE
            val part = dir.copyOf(end)
            val current = i == ends.lastIndex
            part(i * 2).apply {
                text = if (i == 0) first
                    else String(dir, start, end - start, Charsets.UTF_8)
                setTextColor(context.getColor(if (current) R.color.strong else R.color.ink_soft))
                typeface = if (current) Style.BOLD else Style.MEDIUM
                setOnClickListener { onPart(part, current) }
                visibility = View.VISIBLE
            }
            start = end + 1
        }
        for (i in ends.size * 2 - 1 until row.childCount) row.getChildAt(i).visibility = View.GONE
        toEnd = true
        requestLayout()
    }

    private fun part(at: Int): TextView = row.getChildAt(at) as TextView? ?: TextView(context).apply {
        textSize = Style.SECONDARY
        typeface = Style.MEDIUM
        isSingleLine = true
        gravity = Gravity.CENTER
        minWidth = context.dp(Space.TOUCH)
        minHeight = context.dp(Space.TOUCH)
        setPadding(context.dp(Space.SMALL), 0, context.dp(Space.SMALL), 0)
        foreground = context.pressTint(0, context.dp(Space.SMALL))
        lower(this)
        row.addView(this)
    }

    private fun separator(at: Int): View = row.getChildAt(at) ?: TextView(context).apply {
        text = "\u203a"
        textSize = Style.BODY
        setTextColor(context.getColor(R.color.ink_soft))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        gravity = Gravity.CENTER
        minHeight = context.dp(Space.TOUCH)
        lower(this)
        row.addView(this)
    }

    private val edge = context.dp(Space.EDGE).toFloat()
    /** What has scrolled away fades out at the left: painted over, with no layer to draw into. */
    private val fade = Paint().apply {
        val under = context.getColor(R.color.background)
        shader = LinearGradient(0f, 0f, edge, 0f, under, under and 0xffffff, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        if (scrollX <= 0) return
        canvas.save()
        canvas.translate(scrollX.toFloat(), 0f)
        canvas.drawRect(0f, 0f, edge, height.toFloat(), fade)
        canvas.restore()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Also when the count beside it has taken or given back some width.
        if (!toEnd && !changed) return
        toEnd = false
        scrollTo(maxOf(0, row.width - width), 0)
    }
}
