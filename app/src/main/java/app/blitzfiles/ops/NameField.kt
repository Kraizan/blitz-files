package app.blitzfiles.ops

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp

/** What the field is given beyond its share, so that its slant and the button's meet, dp. */
private const val JOIN = 1

/** A field for a file's name or a search: autofill has nothing to put in it. */
@SuppressLint("AppCompatCustomView")
class NameField(context: Context) : EditText(context) {
    override fun getAutofillType() = AUTOFILL_TYPE_NONE
}

/**
 * The name field with its button beside it, the two one height. A button that would take more
 * than two fifths of the row, as with large text, goes below.
 */
@SuppressLint("ViewConstructor")
class NameRow(context: Context, private val field: View, private val button: View) :
    ViewGroup(context) {
    private var below = false

    init {
        addView(field)
        addView(button)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val end = context.dp(Space.SMALL)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        button.measure(free, free)
        val wide = button.measuredWidth
        below = wide > width * 2 / 5
        field.measure(MeasureSpec.makeMeasureSpec(if (below) width else width - wide + context.dp(JOIN),
            MeasureSpec.EXACTLY), free)
        val high = maxOf(field.measuredHeight, if (below) 0 else button.measuredHeight)
        val exact = { size: Int -> MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY) }
        button.measure(exact(minOf(wide, width - end)),
            exact(if (below) button.measuredHeight else high))
        setMeasuredDimension(width,
            if (below) high + context.dp(Space.TIGHT) + button.measuredHeight else high)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        field.layout(0, 0, field.measuredWidth, field.measuredHeight)
        val right = width - context.dp(Space.SMALL)
        val top = if (below) field.measuredHeight + context.dp(Space.TIGHT) else 0
        button.layout(right - button.measuredWidth, top, right, top + button.measuredHeight)
    }
}
