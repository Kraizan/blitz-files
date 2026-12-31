package app.blitzfiles.ops

import app.blitzfiles.design.style
import app.blitzfiles.design.TextStyle
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressSlant

/** What the field is given beyond its share, so that its slant and the button's meet, dp. */
private const val JOIN = 9
/** The button beside a name field, and the room in it at each side, dp. */
private const val NAME_BUTTON_WIDE = 101
private const val NAME_BUTTON_START = 20
private const val NAME_BUTTON_END = 12
/** The room around a name in its field, dp. */
private const val FIELD_PAD = 16
private const val FIELD_PAD_Y = 8
/** The line under a field whose name can't be used, dp, and its lean against the field's. */
private const val WRONG_LINE = 3

/** A field for a file's name or a search: autofill has nothing to put in it. */
@SuppressLint("AppCompatCustomView")
class NameField(context: Context) : EditText(context) {
    /** Whether [showWrong] has its line under it. */
    internal var wrong = false
    /** What its box is filled with, which has to differ from what it lies on. */
    @ColorRes
    internal var fill = R.color.field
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
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        button.measure(free, free)
        val wide = button.measuredWidth
        below = wide > width * 2 / 5
        field.measure(MeasureSpec.makeMeasureSpec(if (below) width else width - wide + context.dp(JOIN),
            MeasureSpec.EXACTLY), free)
        val high = maxOf(field.measuredHeight, if (below) 0 else button.measuredHeight)
        val exact = { size: Int -> MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY) }
        button.measure(exact(minOf(wide, width)),
            exact(if (below) button.measuredHeight else high))
        setMeasuredDimension(width,
            if (below) high + context.dp(Space.TIGHT) + button.measuredHeight else high)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        field.layout(0, 0, field.measuredWidth, field.measuredHeight)
        val right = width
        val top = if (below) field.measuredHeight + context.dp(Space.TIGHT) else 0
        button.layout(right - button.measuredWidth, top, right, top + button.measuredHeight)
    }
}

/**
 * A field for a name, in its box: a file's, or a collection's. Done on the keyboard calls [done],
 * and each change [changed].
 */
fun nameField(
    context: Context, done: () -> Unit, changed: () -> Unit, @ColorRes fill: Int = R.color.field,
) = NameField(context).apply {
    this.fill = fill
    style(TextStyle.ENTRY)
    setHintTextColor(context.getColor(R.color.ink_soft))
    background = fieldShape(context, fill, false)
    padField(this)
    isSingleLine = true
    // The keyboard offers nothing over what it takes for a password that is shown.
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    // Set after the type, which would otherwise bring a password's face with it.
    typeface = Style.REGULAR
    // A single line, set above, would replace a least height in lines.
    minimumHeight = context.dp(Frame.FIELD_HIGH)
    imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    // A file's name is nothing the phone knows about its owner.
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    isSaveEnabled = false
    setOnEditorActionListener { _, action, _ ->
        if (action == EditorInfo.IME_ACTION_DONE) done()
        action == EditorInfo.IME_ACTION_DONE
    }
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = changed()
    })
}

/** The button beside a name field, which [setUsable] fills or greys. */
fun nameButton(activity: Activity, onClick: () -> Unit) =
    activity.textButton("", onClick = onClick).apply {
        textSize = TextStyle.SHEET_BUTTON.sp
        minHeight = activity.dp(Frame.FIELD_HIGH)
        minimumHeight = activity.dp(Frame.FIELD_HIGH)
        setPadding(0, 0, 0, 0)
        minWidth = activity.dp(NAME_BUTTON_WIDE)
        foreground = activity.pressSlant(activity.dp(Style.FIELD_CUT).toFloat(), 0f)
    }

fun Button.setUsable(usable: Boolean) {
    if (isEnabled == usable && background != null) return
    isEnabled = usable
    setTextColor(context.getColor(if (usable) R.color.on_fill_on else R.color.ink_soft))
    background = Slant(context.getColor(if (usable) R.color.fill_on else R.color.off),
        context.dp(Style.FIELD_CUT).toFloat(), 0f)
    setPadding(context.dp(NAME_BUTTON_START), 0, context.dp(NAME_BUTTON_END), 0)
}

/** Draws the line under the field that says its name can't be used, or takes it away. */
fun NameField.showWrong(wrong: Boolean) {
    if (this.wrong == wrong) return
    this.wrong = wrong
    val at = selectionStart to selectionEnd
    background = fieldShape(context, fill, wrong)
    padField(this)
    setSelection(at.first, at.second)
}

/** The right side is cut on a slant, which the name has to stop short of. */
private fun padField(field: View) = with(field.context) {
    field.setPadding(dp(FIELD_PAD), dp(FIELD_PAD_Y), dp(Style.FIELD_CUT + Space.SMALL),
        dp(FIELD_PAD_Y))
}

private fun fieldShape(context: Context, @ColorRes fill: Int, wrong: Boolean): Drawable {
    val cut = context.dp(Style.FIELD_CUT).toFloat()
    val field = Slant(context.getColor(fill), 0f, cut)
    if (!wrong) return field
    val line = Slant(context.getColor(R.color.danger), 0f, cut * 3 / Frame.FIELD_HIGH)
    return LayerDrawable(arrayOf(field, line)).apply {
        setLayerGravity(1, Gravity.BOTTOM)
        setLayerHeight(1, context.dp(WRONG_LINE))
        setLayerWidth(1, ViewGroup.LayoutParams.MATCH_PARENT)
    }
}
