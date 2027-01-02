package app.blitzfiles.view

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.blitzfiles.R
import app.blitzfiles.design.ActionButton
import app.blitzfiles.design.ActionRow
import app.blitzfiles.design.Motion
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.Switch
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.WRAP
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.style


/** The frame's two bars: close, name and second line above; the four actions below. */
class ViewerBars(
    private val activity: Activity,
    /** In the app's colours; otherwise white on dark, whatever the theme. */
    val themed: Boolean,
    onWrap: (Boolean) -> Unit,
    onClose: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit, onDetails: () -> Unit,
    onMore: () -> Unit, onExtract: () -> Unit, onSave: () -> Unit,
) {
    private val ink = if (themed) R.color.ink else R.color.viewer_ink
    private val ground = if (themed) R.color.background else R.color.viewer_bar

    private var wrapping = false

    /** "Wrap lines" beside the switch that settings have. */
    private val wrapLines = TextView(activity).apply {
        setText(R.string.text_wrap)
        style(TextStyle.DETAIL, ink)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = activity.dp(Space.TOUCH)
        compoundDrawablePadding = activity.dp(Space.SMALL)
        visibility = View.GONE
        isFocusable = true
        setOnClickListener {
            wrap(!wrapping)
            onWrap(wrapping)
        }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Switch"
                info.isCheckable = true
                info.isChecked = wrapping
            }
        }
    }

    private val name = words(TextStyle.ITEM, ink).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.MIDDLE
        isAccessibilityHeading = true
    }
    private val second = words(TextStyle.DETAIL, if (themed) R.color.ink_soft else R.color.viewer_ink_soft).apply { maxLines = 2 }

    val top = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(activity.getColor(ground))
        isClickable = true
        addView(ImageButton(activity).apply {
            setImageDrawable(activity.icon(R.drawable.ic_close, ink))
            contentDescription = activity.getString(R.string.close)
            background = pressed()
            setOnClickListener { onClose() }
        }, LinearLayout.LayoutParams(activity.dp(Space.TOUCH), activity.dp(Space.TOUCH))
            .apply { marginStart = activity.dp(Space.BUTTON_EDGE) })
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(activity.dp(Space.SMALL), 0, activity.dp(Space.EDGE), 0)
            addView(name)
            addView(second)
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(wrapLines, LinearLayout.LayoutParams(WRAP, WRAP)
            .apply { marginEnd = activity.dp(Space.EDGE) })
    }

    /** Over the actions: the controls of what is on show. */
    private var above: View? = null

    val bottom = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(activity.getColor(ground))
        isClickable = true
        addView(ActionRow(activity).apply {
            fun add(@DrawableRes icon: Int, @StringRes label: Int, action: () -> Unit) =
                addView(ActionButton(activity, icon, activity.getString(label), ink, ink,
                    action).apply { foreground = pressed() })
            add(R.drawable.ic_share, R.string.share, onShare)
            add(R.drawable.ic_delete, R.string.delete, onDelete)
            deleteButton = getChildAt(childCount - 1)
            actionRow = this
            add(R.drawable.ic_info, R.string.details, onDetails)
            add(R.drawable.ic_more, R.string.more, onMore)
        })
    }

    private lateinit var actionRow: ActionRow
    private lateinit var deleteButton: View
    private val extractButton = ActionButton(activity, R.drawable.ic_copy,
        activity.getString(R.string.zip_extract), ink, ink, onExtract).apply { foreground = pressed() }

    private val saveButton = ActionButton(activity, R.drawable.ic_download,
        activity.getString(R.string.save), ink, ink, onSave).apply { foreground = pressed() }

    /**
     * For a copy of a file another app handed over, Save stands in Delete's place.
     *
     * For a copy of a file inside a ZIP: Delete would only drop the copy, so it goes, and
     * Extract takes its place if the file it was made of is known.
     */
    fun inArchive(copy: Boolean, known: Boolean, handedOver: Boolean = false) {
        val next = if (handedOver) saveButton else if (!copy) deleteButton
            else extractButton.takeIf { known }
        val now = listOf(deleteButton, extractButton, saveButton)
            .firstOrNull { it.parent === actionRow }
        if (next === now) return
        now?.let(actionRow::removeView)
        // After Share.
        next?.let { actionRow.addView(it, 1) }
    }

    fun extra(view: View?) {
        if (view === above) return
        above?.let(bottom::removeView)
        above = view
        view?.let { bottom.addView(it, 0) }
    }

    var shown = true
        private set

    private fun words(style: TextStyle, color: Int) = TextView(activity).apply {
        style(style, color)
    }

    private fun pressed() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),
            ColorDrawable(activity.getColor(R.color.viewer_press)))
        addState(intArrayOf(), ColorDrawable(0))
    }

    /** The "Wrap lines" switch, or none where [on] is null. */
    fun wrap(on: Boolean?) {
        wrapLines.visibility = if (on == null) View.GONE else View.VISIBLE
        if (on == null) return
        wrapping = on
        val mark = Switch(activity, on).apply {
            setBounds(0, 0, activity.dp(Style.SWITCH_WIDE), activity.dp(Style.SWITCH_HIGH))
        }
        wrapLines.setCompoundDrawablesRelative(null, null, mark, null)
    }

    fun title(text: CharSequence) {
        if (name.text.toString() != text.toString()) name.text = text
    }

    fun line(text: CharSequence) {
        if (second.text.toString() != text.toString()) second.text = text
    }

    /** Padding for what the phone's own bars and cutouts cover. */
    fun insets(left: Int, above: Int, right: Int, below: Int) {
        top.setPadding(left, above + activity.dp(Space.SMALL), right, activity.dp(Space.SMALL))
        top.minimumHeight = above + activity.dp(Space.TITLE)
        bottom.setPadding(left + activity.dp(Space.SMALL), activity.dp(Space.TIGHT),
            right + activity.dp(Space.SMALL), below + activity.dp(Space.TIGHT))
    }

    fun show(on: Boolean, animate: Boolean) {
        shown = on
        for (bar in listOf(top, bottom)) {
            bar.animate().cancel()
            bar.visibility = View.VISIBLE
            if (!animate || !Motion.on) {
                bar.alpha = if (on) 1f else 0f
                bar.visibility = if (on) View.VISIBLE else View.INVISIBLE
                continue
            }
            bar.animate().alpha(if (on) 1f else 0f).setDuration(Motion.SMALL)
                .withEndAction { if (!shown) bar.visibility = View.INVISIBLE }
        }
    }
}
