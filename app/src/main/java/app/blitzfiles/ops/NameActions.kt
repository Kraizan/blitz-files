package app.blitzfiles.ops

import android.app.Activity
import android.text.InputType
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.NAME_BYTES
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.extensionOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.parentPath
import app.blitzfiles.design.Choice
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.filterChip
import app.blitzfiles.design.icon
import app.blitzfiles.design.paintChip
import app.blitzfiles.design.pressSlant
import app.blitzfiles.similar.Titles
import app.blitzfiles.similar.suggestedName

/** The line that says what is wrong with a name, dp: its least height and its mark. */
private const val NAME_REASON_HIGH = 32
private const val NAME_REASON_ICON = 20
private val NAME_FORBIDDEN = charArrayOf('/', '\u0000')

/** Whether FAT and exFAT keep [name] as it is; the engine holds the same rule. */
internal fun fitsDrive(name: String) =
    name.none { it < ' ' || it in "\"*:<>?\\|" } && !name.endsWith('.') && !name.endsWith(' ')

/** Rename and New folder, with the name field that takes the dock's place for them. */
class NameActions(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val clashes: Clashes,
    private val subjects: SheetSubjects,
) {
    lateinit var actions: Actions
    lateinit var browser: Browser

    private val selection get() = Session.selection
    private val dialogs get() = views.sheets

    private class Naming(
        /** The name the field starts with. */
        val initial: String,
        val problem: (String) -> String?, val done: (String) -> Unit,
        /** Said while the field is as it started. */
        val note: String? = null,
    )

    private var asked: Naming? = null
    /** The name asked for is the selection's new one. */
    private var renaming = false
    val naming get() = asked != null

    /** Nothing is selected any more: what was being renamed is not. */
    fun selectionGone() {
        if (renaming) cancelNaming()
    }

    /** Explains what is wrong with [name], or null. [taken] holds the folder's names, lowercased. */
    private fun nameProblem(
        name: String, taken: Set<String>, current: String?, at: ByteArray,
    ): String? {
        val wrong = when {
            name.isEmpty() -> R.string.name_empty
            name == "." || name == ".." -> R.string.name_dots
            name.indexOfAny(NAME_FORBIDDEN) >= 0 -> R.string.name_slash
            name.toByteArray().size > NAME_BYTES -> R.string.name_long
            name == current -> R.string.name_same
            Volumes.of(at) != null && !fitsDrive(name) -> R.string.name_drive
            // A change of letter case alone is not a clash.
            name.lowercase() in taken && name.lowercase() != current?.lowercase() ->
                R.string.name_taken
            else -> return null
        }
        return activity.getString(wrong)
    }

    /** Fills [taken] with [dir]'s names, then calls [then]. */
    private fun namesIn(dir: ByteArray, taken: HashSet<String>, then: () -> Unit) {
        Work.stat.execute {
            val names = clashes.lowercaseNames(dir)
            Work.main.post {
                if (names != null) taken.addAll(names)
                then()
            }
        }
    }

    fun rename() {
        val item = selection.all().singleOrNull() ?: return
        val path = item.path
        val name = String(nameIn(path), Charsets.UTF_8)
        val dot = name.lastIndexOf('.')
        val hasExtension = !item.folder && dot > 0
        val taken = HashSet<String>()
        val subject = subjects.about(listOf(item))
        fun start(next: String) {
            val plan = Plan(OpKind.RENAME, listOf(path), listOf(nameIn(path)), listOf(item.folder),
                name = next.toByteArray())
            if (actions.results.run(plan)) actions.selection.clearSelection()
        }
        renaming = true
        val recheck = askName(R.string.rename, name, if (hasExtension) dot else name.length,
            R.string.rename, { nameProblem(it, taken, name, path) }) { next ->
            val old = if (item.folder) "" else extensionOf(name)
            val new = if (item.folder) "" else extensionOf(next)
            if (old == new) start(next) else dialogs.ask(
                activity.getString(R.string.change_extension), subject,
                activity.getString(R.string.change_extension_message,
                    if (old.isEmpty()) activity.getString(R.string.no_extension) else ".$old",
                    if (new.isEmpty()) activity.getString(R.string.no_extension) else ".$new"),
                Choice(activity.getString(R.string.change)) { start(next) })
        }
        namesIn(parentPath(path), taken, recheck)
        if (!item.folder) suggest(path, name)
    }

    /** Offers the title of the document being renamed, once it is found. */
    private fun suggest(path: ByteArray, name: String) {
        val open = asked
        Titles.ask(activity, root, path) { title ->
            if (title == null || asked !== open) return@ask
            val next = suggestedName(title, name) ?: return@ask
            val stem = next.substring(0, next.length - (name.length - name.lastIndexOf('.')))
            titleChip.text = activity.getString(R.string.use_title, stem)
            titleChip.setOnClickListener {
                nameField.setText(next)
                nameField.setSelection(stem.length)
            }
            titleChip.visibility = View.VISIBLE
        }
    }

    fun newFolder() {
        val dest = browser.destination() ?: return
        val taken = HashSet<String>()
        renaming = false
        val recheck = askName(R.string.new_folder, "", 0, R.string.create,
            { nameProblem(it, taken, null, dest) }) { name ->
            actions.results.run(Plan(OpKind.NEW_FOLDER, listOf(dest), listOf(name.toByteArray()), listOf(true),
                dest = dest, name = name.toByteArray()))
        }
        namesIn(dest, taken, recheck)
    }

    /** Asks for the name of a new file in [dir]. */
    fun newFile(title: Int, initial: String, selectTo: Int, confirm: Int, dir: ByteArray, done: (String) -> Unit) {
        val taken = HashSet<String>()
        renaming = false
        val recheck = askName(title, initial, selectTo, confirm, { nameProblem(it, taken, null, dir) }, done = done)
        namesIn(dir, taken, recheck)
    }

    /** Asks for a password, which is kept nowhere. */
    fun password(wrong: Boolean = false, done: (ByteArray) -> Unit) {
        renaming = false
        askName(R.string.zip_password, "", 0, R.string.zip_unlock,
            { if (it.isEmpty()) activity.getString(R.string.zip_needs_password) else null },
            secret = true,
            note = if (wrong) activity.getString(R.string.zip_password_again) else null,
        ) { done(it.toByteArray()) }
    }

    // The name field, in the dock

    private var nameBar: LinearLayout? = null
    private lateinit var nameField: NameField
    private lateinit var nameReason: TextView
    private lateinit var nameButton: Button
    private lateinit var titleChip: TextView

    fun bar(): LinearLayout = nameBar ?: LinearLayout(activity).also { bar ->
        bar.orientation = LinearLayout.VERTICAL
        nameReason = reasonLine()
        bar.addView(nameReason)
        nameField = nameField(activity, ::confirmName, ::checkName).apply { id = R.id.name_field }
        nameButton = nameButton(activity, ::confirmName)
        // The button's slant runs beside the field's, so their boxes overlap.
        bar.addView(NameRow(activity, nameField, nameButton),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(Space.TIGHT) })
        titleChip = makeChip()
        bar.addView(titleChip, LinearLayout.LayoutParams(-2, -2))
        nameBar = bar
    }

    /** The error: its mark where a row's icon is, and its words where a row's are. */
    private fun reasonLine() = TextView(activity).apply {
        textSize = Style.DETAIL
        typeface = Style.BOLD
        setTextColor(activity.getColor(R.color.danger))
        gravity = android.view.Gravity.CENTER_VERTICAL
        minHeight = activity.dp(NAME_REASON_HIGH)
        setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), 0)
        compoundDrawablePadding = activity.dp(Space.MID)
        setCompoundDrawablesRelative(activity.icon(R.drawable.ic_warn, R.color.danger).apply {
            setBounds(0, 0, activity.dp(NAME_REASON_ICON), activity.dp(NAME_REASON_ICON))
        }, null, null, null)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun makeChip() = filterChip(activity, role = null) {}.apply {
        paintChip(this, null, false, activity.dp(Space.EDGE), R.color.field)
        // Straight at the left, as the field it stands under, and in line with it.
        val cut = activity.dp(Style.CHIP_CUT).toFloat()
        val inset = activity.dp(Style.CHIP_INSET)
        background = Slant(activity.getColor(R.color.field), 0f, cut, inset)
        foreground = activity.pressSlant(0f, cut, inset)
        setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), 0)
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    /**
     * Turns the dock into a name field. The part before [selectTo] starts selected. [problem] says
     * what is wrong with a name, or returns null if it can be used. Returns what checks again, for
     * when more is known.
     */
    private fun askName(
        title: Int, initial: String, selectTo: Int, confirm: Int,
        problem: (String) -> String?, secret: Boolean = false, note: String? = null,
        done: (String) -> Unit,
    ): () -> Unit {
        val bar = bar()
        val next = Naming(initial, problem, done, note)
        asked = next
        titleChip.visibility = View.GONE
        bar.accessibilityPaneTitle = activity.getString(title)
        nameField.hint = activity.getString(title)
        nameField.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        nameField.typeface = Style.REGULAR
        nameButton.setText(confirm)
        nameField.setText(initial)
        actions.renderDock()
        views.showVeil(::cancelNaming)
        nameField.requestFocus()
        nameField.setSelection(0, selectTo.coerceIn(0, nameField.text.length))
        nameField.post {
            if (asked === next) keyboard().showSoftInput(nameField, 0)
        }
        showEnd(nameField)
        checkName()
        return { if (asked === next) checkName() }
    }

    /** A name too long for the field shows its end, where the extension is. */
    private fun showEnd(field: EditText) {
        field.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                field.viewTreeObserver.removeOnPreDrawListener(this)
                // After the field has scrolled to its selection, which then stays in sight.
                field.post { field.bringPointIntoView(field.length()) }
                return true
            }
        })
    }

    private fun keyboard() = activity.getSystemService(InputMethodManager::class.java)

    private fun checkName() {
        val typed = nameField.text.toString()
        val wrong = asked?.problem?.invoke(typed)
        // Nothing is said until the name changes; the button is simply off.
        val said = if (typed == asked?.initial) asked?.note else wrong
        if (nameReason.text.toString() != (said ?: "")) nameReason.text = said ?: ""
        nameReason.visibility = if (said == null) View.GONE else View.VISIBLE
        nameButton.setUsable(asked != null && wrong == null)
        // The line under the field says which one is wrong.
        nameField.showWrong(said != null)
    }

    /** The dock goes back before anything is done, so a second tap does nothing. */
    private fun confirmName() {
        val open = asked ?: return
        val typed = nameField.text.toString()
        if (open.problem(typed) != null) return
        cancelNaming()
        open.done(typed)
    }

    fun cancelNaming() {
        if (asked == null) return
        asked = null
        renaming = false
        keyboard().hideSoftInputFromWindow(nameField.windowToken, 0)
        views.takeFocus()
        views.showVeil(null)
        actions.renderDock()
    }
}
