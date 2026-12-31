package app.blitzfiles.apps

import android.content.Context
import android.content.Intent
import android.view.View
import app.blitzfiles.R

/**
 * What the "Unused apps" row of "Free up space" says. Made with that screen, it starts a read;
 * [changed] is called when there is something new to show.
 */
class UnusedEntry(private val context: Context, private val changed: () -> Unit) {
    init {
        UnusedStore.refresh(context)
    }

    private val numbers get() = UnusedStore.numbers(context)

    /** What the unused apps take, or less than zero where there is no size to show. */
    val bytes: Long
        get() = numbers?.takeIf { it.allowed && it.count > 0 }?.bytes ?: NO_SIZE

    val line: String
        get() {
            val known = numbers ?: return context.getString(R.string.apps_looking)
            if (!known.allowed) return context.getString(R.string.apps_need_access)
            val period = context.getString(UnusedStore.period(context).label)
            if (known.count == 0) return context.getString(R.string.apps_none_for, period)
            val count = context.resources.getQuantityString(
                R.plurals.app_count, known.count, known.count)
            return context.getString(R.string.apps_unused_line, count, period)
        }

    /** Whether there is, or may be, something here: else it is no reason to show the list. */
    val worthShowing get() = numbers.let { it == null || !it.allowed || it.count > 0 }

    /** Follows the store while [view] is on screen, so that nothing holds it afterwards. */
    fun follow(view: View) = view.addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            private val listener = changed

            override fun onViewAttachedToWindow(v: View) {
                UnusedStore.onRow = listener
            }

            override fun onViewDetachedFromWindow(v: View) {
                if (UnusedStore.onRow === listener) UnusedStore.onRow = null
            }
        })

    fun open() = context.startActivity(Intent(context, AppsActivity::class.java))
}
