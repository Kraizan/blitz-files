package app.blitzfiles.collections

import android.app.Activity
import android.text.InputFilter
import android.text.InputType
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.ops.NameField
import app.blitzfiles.ops.NameRow
import app.blitzfiles.ops.nameButton
import app.blitzfiles.ops.nameField
import app.blitzfiles.ops.setUsable

/** The longest name a collection can be given. */
private const val LONGEST_NAME = 60

/**
 * Takes a collection's name in a sheet, [start] selected, and gives [done] one that isn't blank.
 * A [rename] also needs it to differ from [start].
 */
fun askName(
    activity: Activity, views: BrowserViews, title: Int, start: String, rename: Boolean = false,
    done: (String) -> Unit,
) {
    lateinit var field: NameField
    lateinit var button: Button
    fun typed() = field.text.toString().trim()
    fun usable() = typed().let { it.isNotEmpty() && !(rename && it == start) }
    fun finish() {
        if (!usable()) return
        val next = typed()
        views.hideSheet()
        done(next)
    }
    button = nameButton(activity, ::finish).apply { setText(R.string.save) }
    field = nameField(activity, ::finish, { button.setUsable(usable()) }, R.color.background).apply {
        filters = arrayOf(InputFilter.LengthFilter(LONGEST_NAME))
        hint = activity.getString(R.string.collection_name)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        // After the type, as the field's own face is.
        typeface = Style.REGULAR
        setSelectAllOnFocus(true)
    }
    // Only now: each change of the text asks for the field.
    field.setText(start)
    button.setUsable(usable())
    val content = FrameLayout(activity).apply {
        val side = activity.dp(Space.EDGE)
        setPadding(0, activity.dp(Space.SMALL), 0, side)
        addView(NameRow(activity, field, button))
    }
    views.sheets.titled(activity.getString(title), content)
    field.requestFocus()
    field.windowInsetsController?.show(WindowInsets.Type.ime())
}
