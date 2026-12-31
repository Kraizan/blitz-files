package app.blitzfiles.groups

import android.app.Activity
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.design.SheetItem
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.documents.Indexer
import app.blitzfiles.ops.NameField
import app.blitzfiles.ops.NameRow
import app.blitzfiles.ops.Look
import app.blitzfiles.ops.textButton

/** The longest name a group can be given. */
private const val LONGEST_GROUP_NAME = 60

/**
 * What the user can do with a group: each choice is kept, so that it holds however the groups
 * come out later. Main thread.
 */
class GroupActions(private val activity: Activity, private val views: BrowserViews) {
    /** Told after a choice has been kept; [gone] if the group of [key] is no longer one. */
    var onChanged: (key: String, gone: Boolean, into: String?) -> Unit = { _, _, _ -> }

    private fun change(key: String, gone: Boolean = false, into: String? = null,
        edit: (Choices) -> Unit) {
        Indexer.change(activity, edit) {
            if (!activity.isDestroyed) onChanged(key, gone, into)
        }
    }

    private fun item(label: Int, icon: Int, action: () -> Unit) =
        SheetItem(activity.getString(label), single = false, icon = icon) {
            views.hideSheet()
            action()
        }

    /** The rows a menu offers for the group of [key], or for a saved search. */
    fun items(key: String, name: String, saved: Boolean): List<SheetItem> = buildList {
        add(item(R.string.rename_group, R.drawable.ic_rename) { rename(key, name, saved) })
        if (saved) {
            add(item(R.string.delete_group, R.drawable.ic_delete) {
                change(key, gone = true) { choices -> choices.saved.removeAll { it.id == key } }
            })
        } else {
            add(item(R.string.merge_group, R.drawable.ic_merge) { merge(key) })
            add(item(R.string.hide_group, R.drawable.ic_hide) {
                change(key, gone = true) { it.record(key).hidden = true }
                views.say(R.string.group_hidden)
            })
        }
    }

    fun menu(key: String, name: String, saved: Boolean) =
        views.sheets.menu(name, null, items(key, name, saved))

    private fun rename(key: String, name: String, saved: Boolean) {
        ask(R.string.rename_group, name) { next ->
            change(key) { choices ->
                if (saved) choices.saved.firstOrNull { it.id == key }?.name = next
                else choices.record(key).renamed = next
            }
        }
    }

    /** Takes a name in a sheet. */
    private fun ask(title: Int, start: String, done: (String) -> Unit) {
        val field = NameField(activity).apply {
            setText(start)
            setSelectAllOnFocus(true)
            hint = activity.getString(R.string.group_name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(android.text.InputFilter.LengthFilter(LONGEST_GROUP_NAME))
            textSize = Style.BODY
            setTextColor(activity.getColor(R.color.ink))
        }
        fun finish() {
            val next = field.text.toString().trim()
            views.hideSheet()
            if (next.isNotEmpty()) done(next)
        }
        val button = activity.textButton(activity.getString(R.string.save), Look.FILLED) { finish() }
        field.setOnEditorActionListener { _, _, _ ->
            finish()
            true
        }
        val content = FrameLayout(activity).apply {
            val side = activity.dp(Space.EDGE)
            setPadding(0, side, 0, side)
            addView(NameRow(activity, field, button))
        }
        views.sheets.custom(activity.getString(title), content) {}
        field.requestFocus()
        field.windowInsetsController?.show(android.view.WindowInsets.Type.ime())
    }

    private fun merge(key: String) {
        Indexer.background({ Groups.all(activity) }) { all ->
            if (activity.isDestroyed) return@background
            val others = all.filter { it.key != key && !it.hidden }
            views.sheets.menu(activity.getString(R.string.merge_group), null, others.map { other ->
                SheetItem(other.name, single = false, icon = R.drawable.ic_document) {
                    views.hideSheet()
                    change(key, gone = true, into = other.key) { it.record(key).into = other.key }
                }
            })
        }
    }

    /** "Doesn't belong here" for the files at [paths]. */
    fun remove(key: String, paths: List<ByteArray>) {
        val wanted = paths.mapTo(HashSet()) { String(it, Charsets.ISO_8859_1) }
        val members = Groups.known(key)?.members.orEmpty()
        val ids = members.filter { String(it.path, Charsets.ISO_8859_1) in wanted }.map { it.id }
        change(key) { it.record(key).removed.addAll(ids) }
        views.say(R.string.removed_from_group)
    }

    /** Keeps a search and its filters as a group; asks for its name. */
    fun save(query: String, filters: String) {
        ask(R.string.save_as_group, query) { name ->
            val id = "s:" + System.currentTimeMillis()
            change(id) { it.saved.add(SavedSearch(id, name, query, filters)) }
            views.say(R.string.saved_as_group)
        }
    }

    /** The hidden groups, to show one again. */
    fun showHidden(done: () -> Unit) {
        Indexer.background({ Groups.all(activity).filter { it.hidden } }) { hidden ->
            if (activity.isDestroyed) return@background
            views.sheets.menu(activity.getString(R.string.hidden_groups), null, hidden.map { group ->
                SheetItem(activity.getString(R.string.show_group_again, group.name),
                    single = false, icon = R.drawable.ic_eye) {
                    views.hideSheet()
                    change(group.key) { it.record(group.key).hidden = false }
                    done()
                }
            })
        }
    }
}
