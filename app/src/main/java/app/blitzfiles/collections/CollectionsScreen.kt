package app.blitzfiles.collections

import app.blitzfiles.design.style
import app.blitzfiles.design.TextStyle
import android.app.Activity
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
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.tintedIcon
import app.blitzfiles.design.title

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Every collection, a row each. It is made when first opened and covers the list. */
class CollectionsScreen(
    private val activity: Activity,
    private val actions: CollectionActions,
    private val onSuggestions: () -> Unit,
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

    val view: View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(activity.getColor(R.color.background))
        // Keeps touches off what is underneath.
        isClickable = true
        addView(ScreenHeader(activity).apply {
            titleOnly()
            title.id = View.NO_ID
            title.title(activity.getString(R.string.collections))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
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

    private fun show(infos: List<CollectionInfo>) {
        rows.removeAllViews()
        scroll.visibility = if (infos.isEmpty()) View.GONE else View.VISIBLE
        if (infos.isEmpty()) {
            empty.visibility = View.VISIBLE
            empty.show(nothing, R.string.new_collection, actions::create)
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
            val row = row(CollectionPicture(activity, info, side), info.name, detail)
            row.setOnClickListener { onOpen(info) }
            row.setOnLongClickListener {
                actions.menu(info.id, ordering = true)
                true
            }
            val more = activity.iconButton(R.drawable.ic_more, R.string.more) {
                actions.menu(info.id, ordering = true)
            }
            more.contentDescription = activity.getString(R.string.more_for, info.name)
            row.addView(more, activity.dp(Space.TOUCH), activity.dp(Space.TOUCH))
            rows.addView(row)
        }
    }

    private fun row(picture: View, name: String, detail: String?) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = activity.dp(Space.ROW)
        setPadding(activity.dp(Space.EDGE), activity.dp(Space.SMALL),
            activity.dp(Space.BUTTON_EDGE), activity.dp(Space.SMALL))
        foreground = activity.pressTint()
        isFocusable = true
        isScreenReaderFocusable = true
        contentDescription = listOfNotNull(name, detail).joinToString(", ")
        addView(picture, LinearLayout.LayoutParams(
            activity.dp(Space.PICTURE), activity.dp(Space.PICTURE))
            .apply { marginEnd = activity.dp(Space.PICTURE_GAP) })
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(words(name, TextStyle.ITEM))
            detail?.let { addView(words(it, TextStyle.DETAIL)) }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
    }

    private fun words(value: String, style: TextStyle) = TextView(activity).apply {
        text = value
        style(style)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
}
