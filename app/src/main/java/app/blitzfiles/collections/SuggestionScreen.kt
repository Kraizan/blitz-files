package app.blitzfiles.collections

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.ScreenHeader
import app.blitzfiles.core.DOT
import app.blitzfiles.core.Dates
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.Work
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.Fill
import app.blitzfiles.design.Frame
import app.blitzfiles.design.MessageAction
import app.blitzfiles.design.PartView
import app.blitzfiles.design.PartsRow
import app.blitzfiles.design.Space
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.sheetText
import app.blitzfiles.design.title
import app.blitzfiles.ops.SelectionMark
import app.blitzfiles.preview.PictureHolder
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.Thumbnails
import app.blitzfiles.similar.Titles

/** The most pictures shown for a suggestion in the list of them all. */
private const val PEEK = 4
private const val PEEK_SIDE = 64
private const val TICK_SIDE = 24
private const val TICK_MARK = 18

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** What a suggestion is called: a series with no name is said to be what it is. */
fun Context.titleOf(suggestion: Suggestion) = when {
    suggestion.source == Source.ADD -> getString(R.string.suggest_add_to, suggestion.name)
    suggestion.name.isEmpty() -> getString(R.string.suggest_alike)
    else -> suggestion.name
}

/** A file as it is shown, with the title its document has, if its name says nothing. */
private class Shown(val file: SuggestedFile, val title: String?)

/** A file's thumbnail, or until there is one, and if there can't be, the mark of its kind. */
@SuppressLint("ViewConstructor")
private class Picture(context: Context, path: ByteArray, art: TypeArt, side: Int) :
    View(context), PictureHolder {
    override var held: Thumbnails.Thumb? = null
        private set
    private val mark: Bitmap
    private val room = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val text = String(path, Charsets.UTF_8)
        val name = text.substringAfterLast('/')
        val kind = iconFor(name)
        mark = art.of(kind, name, false)
        val take = { thumb: Thumbnails.Thumb ->
            if (thumb.bitmap != null) {
                held = thumb
                invalidate()
            }
        }
        val known = Thumbnails.cached(text, -1, side)
        if (known != null) take(known)
        if (known == null || known.soft) {
            Thumbnails.load(text, kind == ICON_VIDEO, side, side, take)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val thumb = held
        val image = thumb?.bitmap
        val shown = image ?: mark
        // A picture fills the square; a mark stands in its middle.
        val wide = if (image != null) width.toFloat() else shown.width.toFloat()
        val high = if (image != null) height.toFloat() else shown.height.toFloat()
        room.set((width - wide) / 2, (height - high) / 2, (width + wide) / 2, (height + high) / 2)
        canvas.drawBitmap(shown, null, room, null)
        if (thumb?.video == true) PlayMark.draw(canvas, 0f, 0f, width, height)
    }
}

/** Whether a file goes in: the selection's mark, or its empty box. */
@SuppressLint("ViewConstructor")
private class Tick(context: Context, label: String, private val changed: () -> Unit) :
    View(context) {
    var on = true
        private set
    private val mark = SelectionMark(context, TICK_SIDE, TICK_MARK)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(2).toFloat()
        color = context.getColor(R.color.ink_soft)
    }

    init {
        contentDescription = label
        foreground = context.pressTint()
        isFocusable = true
        setOnClickListener {
            on = !on
            invalidate()
            changed()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val side = mark.blockHeight
        val left = (width - side) / 2
        val top = (height - side) / 2
        if (on) return mark.draw(canvas, this, left, top, 1f)
        val half = edge.strokeWidth / 2
        canvas.drawRect(left + half, top + half, left + side - half, top + side - half, edge)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.CheckBox"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        @Suppress("DEPRECATION")
        info.isChecked = on
    }
}

/**
 * The suggested collections, over home: all of them with a look at their files, and one with each
 * file, to check, to leave out, and to accept or turn down. Main thread.
 */
class SuggestionScreen(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val onOpenFile: (ByteArray) -> Unit,
    /** It was opened, moved or closed: the screen and the dock follow. */
    private val onShown: () -> Unit,
    /** An answer has changed the suggestions or the collections. */
    private val onChanged: () -> Unit,
) {
    var showing = false
        private set
    /** The buttons of the one on show, which take the search field's place. */
    var bar: View? = null
        private set

    private val art by lazy { TypeArt(activity) }
    private val dates = Dates()

    private val head = ScreenHeader(activity).apply {
        titleOnly()
        title.id = View.NO_ID
    }
    private val content = column().apply {
        val side = activity.dp(Space.EDGE)
        setPadding(side, 0, side, activity.dp(Space.MID))
    }
    private val scroll = ScrollView(activity).apply { addView(content) }
    val view: View = column().apply {
        setBackgroundColor(activity.getColor(R.color.background))
        // Keeps touches off what is underneath.
        isClickable = true
        addView(head, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    /** The one on show came from the list of them all, which Back returns to. */
    private var fromList = false
    private var one = false
    /** The latest asked for, so that an older look never draws over it. */
    private var asked = 0

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun <T> work(job: (Context) -> T, then: (T) -> Unit) {
        val app = activity.applicationContext
        Work.collections.execute {
            val made = job(app)
            Work.main.post { if (!activity.isDestroyed) then(made) }
        }
    }

    /** All of them, or with [only] that one. */
    fun open(only: Suggestion? = null) {
        fromList = false
        if (only == null) list() else detail(only)
    }

    fun back() = if (one && fromList) list() else close()

    fun close() {
        if (!showing) return
        asked++
        showing = false
        bar = null
        content.removeAllViews()
        onShown()
    }

    private fun show(title: String, buttons: View?) {
        head.title.title(title)
        content.removeAllViews()
        scroll.scrollTo(0, 0)
        bar = buttons
        showing = true
        onShown()
    }

    private fun text(value: String, style: TextStyle, lines: Int = 1) =
        activity.sheetText(value, style).apply {
            maxLines = lines
            ellipsize = if (lines == 1) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END
        }

    private fun why(suggestion: Suggestion) = activity.resources.getQuantityString(
        R.plurals.items, suggestion.files.size, suggestion.files.size) + DOT + activity.getString(
        when (suggestion.source) {
            Source.ADD -> R.string.suggest_why_add
            Source.SERIES -> R.string.suggest_why_series
            Source.SEARCH -> R.string.suggest_why_search
        })

    private fun list() {
        val ticket = ++asked
        work({ Suggestions.present(it) }) { found ->
            if (ticket != asked) return@work
            one = false
            show(activity.getString(R.string.suggested_collections), null)
            if (found.isEmpty()) {
                content.addView(text(activity.getString(R.string.suggest_none), TextStyle.SAY, 3))
            }
            found.forEach { content.addView(card(it)) }
        }
    }

    private fun card(suggestion: Suggestion) = column().apply {
        setPadding(0, activity.dp(Space.SMALL), 0, activity.dp(Space.MID))
        foreground = activity.pressTint()
        isFocusable = true
        isScreenReaderFocusable = true
        setOnClickListener {
            fromList = true
            detail(suggestion)
        }
        addView(text(activity.titleOf(suggestion), TextStyle.SUBJECT))
        addView(text(why(suggestion), TextStyle.DETAIL))
        val side = activity.dp(PEEK_SIDE)
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            suggestion.files.take(PEEK).forEach {
                addView(Picture(activity, it.path, art, side),
                    LinearLayout.LayoutParams(side, side).apply {
                        marginEnd = activity.dp(Space.SMALL)
                    })
            }
            val more = suggestion.files.size - PEEK
            if (more > 0) addView(text("+$more", TextStyle.GROUP))
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = activity.dp(Space.SMALL) })
    }

    private fun detail(suggestion: Suggestion) {
        val ticket = ++asked
        work({ context ->
            val files = Suggestions.there(suggestion)
            val titles = Titles.find(context, root, files.map { it.path })
            files.mapIndexed { i, file -> Shown(file, titles[i]?.text) }
        }) { files ->
            if (ticket != asked) return@work
            // Its files have gone meanwhile.
            if (files.size < FEWEST_SUGGESTED) return@work if (fromList) list() else close()
            one = true
            fill(suggestion, files)
        }
    }

    private fun fill(suggestion: Suggestion, files: List<Shown>) {
        val ticks = ArrayList<Tick>()
        fun chosen() = files.filterIndexed { i, _ -> ticks[i].on }.map { it.file }
        val add = if (suggestion.source == Source.ADD) R.string.suggest_add
            else R.string.suggest_create
        fun button(label: Int, fill: Fill, action: () -> Unit) = PartView(
            activity, activity.getString(label), fill, null, TextStyle.SHEET_BUTTON, action)
        val buttons = PartsRow(activity).apply {
            addView(button(R.string.dismiss, Fill.QUIET) { reject(suggestion) })
            addView(button(add, Fill.FILLED) {
                val picked = chosen()
                if (picked.isEmpty()) views.say(R.string.suggest_pick_one)
                else accept(suggestion, picked)
            })
        }
        show(activity.titleOf(suggestion), buttons)
        content.addView(text(why(suggestion), TextStyle.DETAIL, 2))
        val count = text("", TextStyle.DETAIL, 2)
        fun counted() {
            count.text = activity.getString(R.string.suggest_picked, chosen().size, files.size)
        }
        content.addView(count)
        files.forEach { content.addView(row(it, ::counted, ticks)) }
        counted()
    }

    private fun row(shown: Shown, changed: () -> Unit, ticks: MutableList<Tick>) =
        LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dp(Space.ROW)
            setPadding(0, activity.dp(Space.SMALL), 0, activity.dp(Space.SMALL))
            val path = shown.file.path
            val name = String(nameIn(path), Charsets.UTF_8)
            val side = activity.dp(Space.PICTURE)
            val words = column().apply {
                foreground = activity.pressTint()
                isFocusable = true
                isScreenReaderFocusable = true
                addView(text(name, TextStyle.ENTRY, 2))
                shown.title?.let { addView(text(it, TextStyle.DETAIL, 2)) }
                addView(text(whereAndWhen(shown.file), TextStyle.DETAIL, 2))
                setOnClickListener { onOpenFile(path) }
            }
            val picture = Picture(activity, path, art, side)
            picture.setOnClickListener { onOpenFile(path) }
            addView(picture, LinearLayout.LayoutParams(side, side).apply {
                marginEnd = activity.dp(Space.PICTURE_GAP)
            })
            addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
            val tick = Tick(activity, activity.getString(R.string.suggest_include, name), changed)
            ticks.add(tick)
            addView(tick, activity.dp(Space.TOUCH), activity.dp(Space.TOUCH))
        }

    /** The folder, from the top of storage, then size and date. */
    private fun whereAndWhen(file: SuggestedFile): String {
        val folder = String(file.path, Charsets.UTF_8).substringBeforeLast('/')
            .removePrefix(String(root, Charsets.UTF_8)).trim('/')
        return listOf(
            folder.ifEmpty { activity.getString(R.string.internal_storage) },
            Formatter.formatShortFileSize(activity, file.size),
            dates.day(file.time),
        ).joinToString(DOT)
    }

    /** Says what was done, with a way back, and leaves the one that is answered. */
    private fun answered(said: String, undo: (Context) -> Unit) {
        views.notes.say(said, action = MessageAction(activity.getString(R.string.undo)) {
            work(undo) {
                onChanged()
                if (showing && !one) list()
            }
        })
        onChanged()
        if (fromList && Suggestions.all.isNotEmpty()) list() else close()
    }

    private fun reject(suggestion: Suggestion) {
        // Once: a second tap has nothing to press.
        if (!one) return
        one = false
        work({ Suggestions.reject(it, suggestion) }) { answer ->
            answered(activity.getString(R.string.suggest_dismissed)) {
                Suggestions.undoReject(it, suggestion, answer)
            }
        }
    }

    private fun accept(suggestion: Suggestion, chosen: List<SuggestedFile>) {
        fun make(name: String) = work({ Suggestions.accept(it, suggestion, name, chosen) }) { done ->
            if (done == null) {
                one = true
                return@work views.say(R.string.not_added)
            }
            val said = activity.getString(
                if (done.added != null) R.string.added_to else R.string.suggest_created, name)
            answered(said) { Suggestions.undoAccept(it, done) }
        }
        if (!one) return
        // No name worth giving: the user's own.
        if (suggestion.name.isEmpty()) {
            return askName(activity, views, R.string.new_collection, "", done = { make(it) })
        }
        one = false
        make(suggestion.name)
    }
}
