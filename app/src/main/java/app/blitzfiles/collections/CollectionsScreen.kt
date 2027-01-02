package app.blitzfiles.collections

import app.blitzfiles.design.style
import app.blitzfiles.design.TextStyle
import android.app.Activity
import android.graphics.Canvas
import android.view.accessibility.AccessibilityNodeInfo
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.browse.COVERED_TAG
import app.blitzfiles.browse.Empty
import app.blitzfiles.browse.EmptyState
import app.blitzfiles.browse.ScreenHeader
import app.blitzfiles.browse.Shape
import app.blitzfiles.core.DOT
import app.blitzfiles.core.Work
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.tintedIcon
import app.blitzfiles.design.title
import app.blitzfiles.ops.ActionButton
import app.blitzfiles.ops.ActionRow
import app.blitzfiles.ops.SelectionMark
import app.blitzfiles.ops.Session

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val OPAQUE = 255

/**
 * Every collection, a row each. It is made when first opened and covers the list. Holding a row
 * selects collections, to delete them.
 */
class CollectionsScreen(
    private val activity: Activity,
    private val actions: CollectionActions,
    private val onSuggestions: () -> Unit,
    /** The selection has started, changed or ended. */
    private val onSelection: () -> Unit,
    private val onOpen: (CollectionInfo) -> Unit,
) {
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private val scroll = ScrollView(activity).apply {
        tag = COVERED_TAG
        clipToPadding = false
        addView(rows)
    }

    private val empty by lazy(LazyThreadSafetyMode.NONE) {
        EmptyState(activity).also { body.addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
    }

    private val nothing = Empty(R.string.no_collections, R.string.no_collections_line,
        Shape.SHEETS, R.drawable.ic_collection)

    private val body = FrameLayout(activity).apply {
        addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    /** By id, kept where it outlives the activity. */
    private val picked get() = Session.collectionsPicked

    private val header = ScreenHeader(activity).apply {
        titleOnly()
        title.id = View.NO_ID
        title.title(activity.getString(R.string.collections))
        clearTool { clearSelection() }
    }

    /** The dock's actions while collections are selected. */
    val bar: View by lazy {
        ActionRow(activity).apply {
            addView(ActionButton(activity, R.drawable.ic_select_all,
                activity.getString(R.string.select_all)) {
                listed.forEach { picked.add(it) }
                selectionChanged()
            })
            addView(ActionButton(activity, R.drawable.ic_delete,
                activity.getString(R.string.delete)) {
                actions.delete(picked.toList(), ::clearSelection)
            })
        }
    }

    /** The ids of the collections shown. */
    private var listed = emptyList<String>()

    val view: View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(activity.getColor(R.color.background))
        // Keeps touches off what is underneath.
        isClickable = true
        addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    /** The latest look, so that an older one never draws over a newer. */
    private var asked = 0

    /** Shows what is kept, and with [look] then what storage says of it. */
    fun refresh(look: Boolean = false) {
        val app = activity.applicationContext
        val ticket = ++asked
        fun draw(infos: List<CollectionInfo>) = Work.main.post {
            if (ticket == asked && !activity.isDestroyed) show(infos)
        }
        Work.collections.execute {
            val infos = Collections.infos(app)
            draw(infos)
            if (look && Collections.look(app, infos.map { it.id })) draw(Collections.infos(app))
        }
    }

    fun clearSelection() {
        if (picked.isEmpty()) return
        picked.clear()
        selectionChanged()
    }

    private fun toggle(id: String) {
        if (!picked.remove(id)) picked.add(id)
        selectionChanged()
    }

    private fun selectionChanged() {
        paint()
        onSelection()
    }

    /** Shows what is selected, on the rows there are. */
    private fun paint() {
        header.selected(picked.size, R.string.collections)
        val selecting = picked.isNotEmpty()
        for (i in 0 until rows.childCount) {
            val row = rows.getChildAt(i) as Row
            val id = row.key
            if (id != null) {
                row.mark(id in picked, selecting)
            } else {
                // New and suggested collections are not things to select.
                row.isEnabled = !selecting
                row.alpha = if (selecting) Style.DIMMED else 1f
            }
        }
    }

    private fun show(infos: List<CollectionInfo>) {
        listed = infos.map { it.id }
        // Deleted meanwhile, as by an operation that has ended.
        val dropped = picked.retainAll(listed.toHashSet())
        rows.removeAllViews()
        scroll.visibility = if (infos.isEmpty()) View.GONE else View.VISIBLE
        if (infos.isEmpty()) {
            empty.visibility = View.VISIBLE
            empty.show(nothing, R.string.new_collection, actions::create)
            paint()
            if (dropped) onSelection()
            return
        }
        if (body.childCount > 1) empty.visibility = View.GONE
        val side = activity.dp(Space.PICTURE)
        val plus = ImageView(activity).apply {
            setImageDrawable(activity.tintedIcon(R.drawable.ic_new_folder))
            scaleType = ImageView.ScaleType.CENTER
        }
        rows.addView(row(plus, activity.getString(R.string.new_collection), null).apply {
            setOnClickListener { actions.create() }
        })
        val suggested = Suggestions.all.size
        if (suggested > 0) {
            val mark = ImageView(activity).apply {
                setImageDrawable(activity.tintedIcon(R.drawable.ic_collection))
                scaleType = ImageView.ScaleType.CENTER
            }
            rows.addView(row(mark, activity.getString(R.string.suggested_collections),
                activity.resources.getQuantityString(R.plurals.suggestions, suggested, suggested))
                .apply { setOnClickListener { onSuggestions() } })
        }
        for (info in infos) {
            val detail = if (info.search != null) activity.getString(R.string.saved_search)
                else activity.resources.getQuantityString(
                    R.plurals.items, info.count, info.count) +
                    DOT + Formatter.formatShortFileSize(activity, info.bytes)
            val row = row(CollectionPicture(activity, info, side), info.name, detail, info.id)
            row.setOnClickListener { if (picked.isEmpty()) onOpen(info) else toggle(info.id) }
            row.setOnLongClickListener {
                toggle(info.id)
                true
            }
            val more = activity.iconButton(R.drawable.ic_more, R.string.more) {
                actions.menu(info.id, ordering = true)
            }
            more.contentDescription = activity.getString(R.string.more_for, info.name)
            row.more = more
            row.addView(more, activity.dp(Space.TOUCH), activity.dp(Space.TOUCH))
            rows.addView(row)
        }
        paint()
        if (dropped) onSelection()
    }

    private fun row(picture: View, name: String, detail: String?, id: String? = null) =
        Row(picture, name, detail, id)

    /** A picture beside a name and a line; one with [key] is a collection's, and can be picked. */
    private inner class Row(
        private val picture: View, name: String, detail: String?, val key: String?,
    ) : LinearLayout(activity) {
        var more: View? = null
        private var picked = false
        private var selecting = false
        private val tick = SelectionMark(activity)
        private val fill = Slant(activity.getColor(R.color.selected), 0f,
            activity.dp(Frame.PICKED_CUT).toFloat(), activity.dp(Style.SELECTED_INSET))
        private val name = words(name, TextStyle.ITEM)
        private val detail = detail?.let { words(it, TextStyle.DETAIL) }

        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dp(Space.ROW)
            fill.alpha = 0
            background = fill
            // After the background, whose own padding would replace it.
            setPadding(activity.dp(Space.EDGE), activity.dp(Space.SMALL),
                activity.dp(Space.BUTTON_EDGE), activity.dp(Space.SMALL))
            foreground = activity.pressTint()
            isFocusable = true
            isScreenReaderFocusable = true
            contentDescription = listOfNotNull(name, detail).joinToString(", ")
            addView(picture, LayoutParams(activity.dp(Space.PICTURE), activity.dp(Space.PICTURE))
                .apply { marginEnd = activity.dp(Space.PICTURE_GAP) })
            addView(LinearLayout(activity).apply {
                orientation = VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(this@Row.name)
                this@Row.detail?.let(::addView)
            }, LayoutParams(0, WRAP, 1f))
        }

        fun mark(on: Boolean, during: Boolean) {
            picked = on
            selecting = during
            fill.alpha = if (on) OPAQUE else 0
            // Under the tick, the empty space keeps the words where they are.
            picture.visibility = if (on) View.INVISIBLE else View.VISIBLE
            // Its room is kept, so that nothing moves.
            more?.visibility = if (during) View.INVISIBLE else View.VISIBLE
            name.style(TextStyle.ITEM, if (on) R.color.on_selected else TextStyle.ITEM.color)
            detail?.style(TextStyle.DETAIL, if (on) R.color.on_selected else TextStyle.DETAIL.color)
            invalidate()
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (picked) tick.draw(canvas, this, picture.left.toFloat(), picture.top.toFloat(), 1f)
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (!selecting || key == null) return
            info.isCheckable = true
            @Suppress("DEPRECATION")
            info.isChecked = picked
        }
    }

    private fun words(value: String, style: TextStyle) = TextView(activity).apply {
        text = value
        style(style)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
}
