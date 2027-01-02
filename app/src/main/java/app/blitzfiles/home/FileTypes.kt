package app.blitzfiles.home

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import app.blitzfiles.R
import app.blitzfiles.design.Radius
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TapView
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.lineHeight
import app.blitzfiles.design.pressRounded
import app.blitzfiles.design.rounded
import app.blitzfiles.design.textPaint


/** A way in to a kind of file: its mark, name and count. Always in the same place. */
@SuppressLint("ViewConstructor")
internal class TypeButton(
    context: Context, private val label: String,
    /** A drawable, or zero for the letters [mark]. */
    @DrawableRes iconId: Int, private val mark: String = "",
) : TapView(context) {
    private val icon = if (iconId == 0) null else context.icon(iconId, R.color.accent)
    private val letters = context.textPaint(TextStyle.ACTION, R.color.accent).apply {
        typeface = Style.BOLD
        textAlign = Paint.Align.CENTER
    }
    private val name = context.textPaint(TextStyle.ACTION).apply { textAlign = Paint.Align.CENTER }
    private val count = context.textPaint(TextStyle.LABEL).apply {
        textSize = textSize * Style.TINY / Style.SMALL
        textAlign = Paint.Align.CENTER
    }
    private var number = ""
    private var shortName = label

    init {
        contentDescription = label
        foreground = context.pressRounded(Radius.TILE)
    }

    fun show(items: Int) {
        val next = "%,d".format(items)
        if (next == number) return
        number = next
        contentDescription = context.getString(R.string.type_count, label,
            resources.getQuantityString(R.plurals.items, items, items))
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
            context.dp(Style.ICON) + name.lineHeight + count.lineHeight + context.dp(Space.MID) * 2)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // A long name is made smaller before it is cut.
        val full = context.textPaint(TextStyle.ACTION).textSize
        name.textSize = full
        val room = w - context.dp(Space.TIGHT).toFloat()
        val taken = name.measureText(label)
        if (taken > room) name.textSize = maxOf(full * 3 / 4, full * room / taken)
        shortName = android.text.TextUtils.ellipsize(label, name, room,
            android.text.TextUtils.TruncateAt.END).toString()
    }

    override fun onDraw(canvas: Canvas) {
        val side = context.dp(Style.ICON)
        var top = context.dp(Space.MID)
        val middle = width / 2f
        if (icon != null) {
            val left = (width - side) / 2
            icon.setBounds(left, top, left + side, top + side)
            icon.draw(canvas)
        } else {
            canvas.drawText(mark, middle,
                top + side / 2f - (letters.ascent() + letters.descent()) / 2, letters)
        }
        top += side
        canvas.drawText(shortName, middle, top - name.ascent(), name)
        top += name.lineHeight
        canvas.drawText(number, middle, top - count.ascent(), count)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/** [buttons] on one card, four to a row, or two with large text. */
internal fun typeGrid(context: Context, buttons: List<TypeButton>) = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    background = context.rounded(R.color.surface, Radius.CARD)
    val columns = if (resources.configuration.fontScale >= 1.3f) 2 else 4
    for (row in buttons.chunked(columns)) {
        val line = LinearLayout(context)
        for (button in row) {
            line.addView(button, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
    }
}
