package app.blitzfiles.apps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.twoLines
import app.blitzfiles.ops.SelectionMark
import java.text.DateFormat
import java.util.Date

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** A line of the list: an app, or words over or instead of some. */
sealed class Line {
    class App(val app: InstalledApp) : Line()
    class Words(val text: Int, val heading: Boolean) : Line()
}

/** What the list asks of its screen. */
interface AppActions {
    fun selected(name: String): Boolean
    val selecting: Boolean
    fun icon(name: String): Drawable?
    /** A tap: Android's page about it, or, while selecting, in or out of the selection. */
    fun tapped(app: InstalledApp)
    fun toggle(app: InstalledApp)
    fun uninstall(app: InstalledApp)
}

class AppAdapter(private val actions: AppActions) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var lines = emptyList<Line>()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    // The year always: what is listed here is old.
    private val dates = DateFormat.getDateInstance(DateFormat.MEDIUM)

    override fun getItemCount() = lines.size

    override fun getItemViewType(position: Int) = when (val line = lines[position]) {
        is Line.App -> 0
        is Line.Words -> if (line.heading) 1 else 2
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view = if (viewType == 0) AppRow(parent.context)
            else words(parent.context, viewType == 1)
        view.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
        return object : RecyclerView.ViewHolder(view) {}
    }

    private fun words(context: Context, heading: Boolean) = TextView(context).apply {
        textSize = if (heading) Style.BODY else Style.DETAIL
        if (heading) typeface = Style.BOLD
        setTextColor(context.getColor(if (heading) R.color.ink else R.color.ink_soft))
        setPadding(context.dp(Space.EDGE), context.dp(if (heading) Space.SECTION else Space.SMALL),
            context.dp(Space.EDGE), context.dp(Space.TIGHT))
        isAccessibilityHeading = heading
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val line = lines[position]) {
            is Line.App -> (holder.itemView as AppRow).show(line.app)
            is Line.Words -> (holder.itemView as TextView).setText(line.text)
        }
    }

    /** An app: its icon, name, size and last use, and a button to uninstall it. */
    private inner class AppRow(context: Context) : LinearLayout(context) {
        private var app: InstalledApp? = null
        private var picked = false
        private val mark = SelectionMark(context)
        private val side = context.dp(Space.PICTURE)
        private val none = ColorDrawable(0)
        private val shape = Slant(context.getColor(R.color.selected), 0f,
            context.dp(Frame.PICKED_CUT).toFloat(), context.dp(Style.SELECTED_INSET))

        private val words = object : TextView(context) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                if (!picked) return
                val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - paddingStart - side
                    else paddingStart
                mark.draw(canvas, this, left.toFloat(), (height - mark.blockHeight) / 2, 1f)
            }

            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.isCheckable = actions.selecting
                @Suppress("DEPRECATION")
                info.isChecked = picked
                fun action(id: Int, label: Int) = info.addAction(
                    AccessibilityNodeInfo.AccessibilityAction(id, context.getString(label)))
                if (!actions.selecting) {
                    action(AccessibilityNodeInfo.ACTION_CLICK, R.string.open_app_info)
                }
                action(AccessibilityNodeInfo.ACTION_LONG_CLICK,
                    if (picked) R.string.unselect_app else R.string.select_app)
                action(R.id.action_uninstall, R.string.uninstall)
            }

            override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
                if (action != R.id.action_uninstall) {
                    return super.performAccessibilityAction(action, arguments)
                }
                actions.uninstall(app ?: return false)
                return true
            }
        }.apply {
            textSize = Style.BODY
            typeface = Style.MEDIUM
            minHeight = context.dp(Space.ROW)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = context.dp(Space.PICTURE_GAP)
            setPadding(context.dp(Space.EDGE), context.dp(Space.SMALL),
                context.dp(Space.SMALL), context.dp(Space.SMALL))
            foreground = context.pressTint()
            setOnClickListener { app?.let(actions::tapped) }
            setOnLongClickListener {
                app?.let(actions::toggle)
                true
            }
        }

        private val button = context.iconButton(R.drawable.ic_delete, R.string.uninstall) {
            app?.let(actions::uninstall)
        }

        init {
            gravity = Gravity.CENTER_VERTICAL
            background = shape
            // The background's own padding would move the words.
            setPadding(0, 0, context.dp(Space.BUTTON_EDGE), 0)
            addView(words, LayoutParams(0, WRAP, 1f))
            addView(button, context.dp(Space.TOUCH), context.dp(Space.TOUCH))
        }

        fun show(next: InstalledApp) {
            app = next
            picked = actions.selected(next.name)
            shape.alpha = if (picked) 255 else 0
            val ink = context.getColor(if (picked) R.color.on_selected else R.color.ink)
            val soft = context.getColor(if (picked) R.color.on_selected else R.color.ink_soft)
            words.setTextColor(ink)
            words.text = describe(next, ink, soft)
            // Under the mark, the empty space keeps the words where they are.
            val icon = if (picked) none else actions.icon(next.name) ?: none
            icon.setBounds(0, 0, side, side)
            words.setCompoundDrawablesRelative(icon, null, null, null)
            words.invalidate()
            // Its room stays, so that selecting moves nothing.
            button.visibility = if (actions.selecting) View.INVISIBLE else View.VISIBLE
            button.contentDescription = context.getString(R.string.uninstall_named, next.label)
        }

        private fun describe(app: InstalledApp, ink: Int, soft: Int): CharSequence {
            val size = if (app.bytes == NO_SIZE) context.getString(R.string.unknown_size)
                else Formatter.formatShortFileSize(context, app.bytes)
            val used = if (app.lastUsed == 0L) context.getString(R.string.no_record_of_use)
                else context.getString(R.string.last_used, dates.format(Date(app.lastUsed)))
            val detail = context.getString(R.string.app_detail, size, used)
            return twoLines(app.label, detail, soft).apply {
                val at = app.label.length + 1
                fun set(span: Any, from: Int, to: Int) =
                    setSpan(span, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val sized = detail.indexOf(size)
                if (sized >= 0) {
                    set(StyleSpan(android.graphics.Typeface.BOLD), at + sized, at + sized + size.length)
                    set(ForegroundColorSpan(ink), at + sized, at + sized + size.length)
                }
            }
        }
    }
}
