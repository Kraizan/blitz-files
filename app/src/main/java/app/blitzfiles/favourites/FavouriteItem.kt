package app.blitzfiles.favourites

import android.content.Context
import app.blitzfiles.R
import app.blitzfiles.design.MessageAction
import app.blitzfiles.design.SheetItem
import app.blitzfiles.ops.Picked

/**
 * More's entry for the selection: add to favourites, or remove once all of it is one. Either ends
 * the selection with [done], and can be undone.
 */
fun favouriteItem(
    context: Context, picked: List<Picked>,
    item: (label: Int, icon: Int, action: () -> Unit) -> SheetItem, done: () -> Unit,
    say: (String, MessageAction?) -> Unit,
): SheetItem {
    Favourites.load(context)
    val all = picked.all { Favourites.has(it.path) }
    val label = if (all) R.string.remove_from_favourites else R.string.add_to_favourites
    return item(label, R.drawable.ic_star) {
        // Those it changes, which is what Undo changes back.
        val changed = picked.filter { Favourites.has(it.path) == all }
        fun set(on: Boolean) {
            if (on) Favourites.add(context, changed.map { it.path to it.folder })
            else Favourites.remove(context, changed.map { it.path })
        }
        fun told(on: Boolean) = context.getString(
            if (on) R.string.added_to_favourites else R.string.removed_from_favourites)
        set(!all)
        done()
        say(told(!all), MessageAction(context.getString(R.string.undo)) {
            set(all)
            say(told(all), null)
        })
    }
}
