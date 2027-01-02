package app.blitzfiles.design

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import app.blitzfiles.BuildConfig
import app.blitzfiles.R
import app.blitzfiles.core.DOT
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.Work
import app.blitzfiles.core.markText
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.Thumbnails

private const val LINES = 200
/** The tag of a sheet's buttons, which stay in sight while the rest scrolls. */
const val STICKY = "sticky"

/** What a sheet is about: its icon or picture, its name or count, and its size if known. */
class About(
    val kind: Int,
    val name: String,
    val size: String? = null,
    /** The file to take a picture from, if it is one that has one. */
    val picture: String? = null,
    /** How many items it stands for, if more than one; its mark is then the number. */
    val count: Int = 0,
    /** What is read off the main thread and added to the line about it, or null. */
    val later: ((stopped: () -> Boolean) -> String?)? = null,
)

class Choice(
    val label: String,
    val danger: Boolean = false,
    /** The main one of several. One choice beside Cancel always is. */
    val filled: Boolean = false,
    val action: () -> Unit,
)

/** A group of choices of one, under its name. */
class Group(val label: String, val items: List<SheetItem>)

/**
 * Text in a box [line] sp high for each line, whatever the face's own height, so that what is
 * below it stands where the drawing has it.
 */
fun Context.sheetText(
    value: CharSequence, style: TextStyle, @ColorRes color: Int = style.color,
) = TextView(this).apply {
    text = value
    style(style, color)
    includeFontPadding = false
    isFallbackLineSpacing = false
    val metrics = paint.fontMetricsInt
    val extra = spPx(style.line).toInt() - (metrics.descent - metrics.ascent)
    setLineSpacing(extra.toFloat(), 1f)
    // Half above the first line and half below the last, as the drawing sets a line.
    setPadding(0, extra / 2, 0, extra - extra / 2)
}

/** The mark of what a sheet is about: its extension, folder or count on a rounded tile. */
@SuppressLint("ViewConstructor")
private class Tile(context: Context, private val about: About) : View(context) {
    private val counted = about.count > 1
    private val folder = !counted && about.kind == ICON_FOLDER
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (counted) R.color.accent else R.color.surface_high)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (counted) R.color.on_accent else R.color.ink_soft)
        textSize = resources.displayMetrics.density * if (counted) Style.MARK else Style.TINY
        typeface = Style.BOLD
        textAlign = Paint.Align.CENTER
    }
    private val mark = if (folder) context.icon(R.drawable.ic_folder, R.color.accent) else null
    private val round = context.dp(Radius.MARK).toFloat()
    private val shape = Path()
    private val box = RectF()
    var picture: Thumbnails.Thumb? = null
        set(value) {
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        box.set(0f, 0f, w.toFloat(), h.toFloat())
        shape.rewind()
        shape.addRoundRect(box, round, round, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val image = picture?.bitmap
        if (image != null) {
            canvas.save()
            canvas.clipPath(shape)
            canvas.drawBitmap(image, null, box, null)
            if (picture?.video == true) PlayMark.draw(canvas, 0f, 0f, width, height)
            canvas.restore()
            return
        }
        canvas.drawPath(shape, fill)
        mark?.let {
            val side = width * 3 / 5
            val at = (width - side) / 2
            it.setBounds(at, at, at + side, at + side)
            it.draw(canvas)
            return
        }
        val text = if (counted) about.count.toString() else markText(about.name).orEmpty()
        // Room at both sides, whatever the letters.
        val room = w - Space.MID * resources.displayMetrics.density
        val wide = ink.measureText(text)
        if (wide > room) ink.textSize *= room / wide
        canvas.drawText(text, w / 2, h / 2 - (ink.ascent() + ink.descent()) / 2, ink)
    }
}

/**
 * The app's questions, menus and details: sheets that rise from the bottom over a scrim, one at
 * a time, all in one frame. A sheet is gone before its button acts, so a second tap, on it or on
 * what asked for it, does nothing. Dragging it away, tapping the scrim and Back all mean Cancel.
 *
 * [host] holds the sheet over [behind], which is all of the app.
 */
class Sheets(
    private val activity: Activity,
    private val host: FrameLayout,
    var behind: ViewGroup,
) {
    private var shown: View? = null
    /** How many sheets have been closed or replaced: what one was reading stops then. */
    @Volatile
    private var opened = 0
    private var closed: (() -> Unit)? = null

    val showing get() = shown != null

    /** The user's own way out, by the scrim or Back: it leaves as it came, downwards. */
    fun cancel() {
        val panel = (shown as? ViewGroup)?.getChildAt(0) as? SheetPanel ?: return dismiss()
        panel.leave()
    }

    /** Gone at once: something else takes its place, or its button is about to act. */
    fun dismiss() {
        val open = release() ?: return
        host.removeView(open)
    }

    /** The sheet no longer counts as open, though it may still be on its way out. */
    private fun release(): View? {
        val open = shown ?: return null
        shown = null
        opened++
        closed?.invoke()
        closed = null
        behind.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        behind.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        if (open.findFocus() is EditText) {
            // Its keyboard goes with it, and focus to what is behind: left to look for a place,
            // it may land in the search field there.
            hideKeyboard(open)
            behind.requestFocus()
        }
        return open
    }

    private fun LinearLayout.put(view: View, above: Int = 0, below: Int = 0, height: Int = WRAP) =
        addView(view, LinearLayout.LayoutParams(MATCH, height).apply {
            topMargin = activity.dp(above)
            bottomMargin = activity.dp(below)
        })

    private fun content() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    /** A mark, and beside it a name over a line about it. The line is kept even when empty. */
    private fun header(about: About, title: String = about.name, meta: String? = about.size): View {
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dp(Frame.HEAD)
        }
        val tile = Tile(activity, about)
        val side = activity.dp(Frame.TILE)
        row.addView(tile, side, side)
        about.picture?.let { path ->
            Thumbnails.load(path, about.kind == ICON_VIDEO, side, side) { tile.picture = it }
        }
        val words = content()
        words.put(activity.sheetText(title, TextStyle.SUBJECT).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            if (title != about.name) isAccessibilityHeading = true
        })
        val under = activity.sheetText(meta.orEmpty(), TextStyle.DETAIL).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        // Nothing will ever stand under the name: it stands beside the mark's middle.
        if (meta == null && about.later == null) under.visibility = View.GONE
        words.put(under)
        row.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            marginStart = activity.dp(Frame.TILE_GAP)
        })
        about.later?.let { read ->
            // Made before this sheet is open: opening it closes any other first.
            val own = opened + if (showing) 1 else 0
            Thread({
                val more = read { opened > own }
                Work.main.post {
                    if (more != null) {
                        under.text = listOfNotNull(meta, more).joinToString(DOT)
                    }
                }
            }, "blitz-sheet").start()
        }
        return row
    }

    private fun heading(title: String, meta: String?) = content().apply {
        put(activity.sheetText(title, TextStyle.SHEET_TITLE).apply {
            isAccessibilityHeading = true
        })
        meta?.let { put(activity.sheetText(it, TextStyle.DETAIL)) }
    }

    private fun say(text: String) = activity.sheetText(text, TextStyle.SAY)

    private fun LinearLayout.say(text: String, last: Boolean) =
        put(say(text).apply { if (last) gapUnder(Frame.TEXT_TO_BUTTONS) }, Frame.TEXT_ABOVE)

    /** A button that does nothing once its sheet has gone. */
    private fun button(sheet: () -> View?, label: String, fill: Fill, action: () -> Unit) =
        PartView(activity, label, fill, null, TextStyle.SHEET_BUTTON) {
            if (shown !== sheet()) return@PartView
            dismiss()
            action()
        }

    private fun buttons(parts: List<View>) = PartsRow(activity).apply {
        tag = STICKY
        setBackgroundColor(activity.getColor(R.color.surface))
        parts.forEach(::addView)
    }

    /**
     * A question. [title] stands beside [about]'s mark, over its name and size; or, with
     * [aboutFirst], [about] heads the sheet and [title] starts what is said. [message] says what
     * will happen. Cancel and one choice stand side by side, or the three choices alone.
     */
    fun ask(
        title: String, about: About?, message: String, vararg choices: Choice,
        aboutFirst: Boolean = false,
        /** What the quiet button says. */
        @StringRes dismissal: Int = R.string.cancel,
    ) {
        var sheet: View? = null
        val content = content()
        when {
            about == null -> content.put(heading(title, null))
            aboutFirst -> content.put(header(about))
            else -> content.put(header(about, title,
                listOfNotNull(about.name, about.size).joinToString(DOT)))
        }
        content.say(message, true)
        val made = choices.map { choice ->
            val fill = when {
                choice.danger -> Fill.DANGER
                choice.filled || choices.size == 1 -> Fill.FILLED
                else -> Fill.QUIET
            }
            button({ sheet }, choice.label, fill, choice.action)
        }
        val cancel = if (choices.size >= 3) null
            else button({ sheet }, activity.getString(dismissal), Fill.QUIET) {}
        content.put(buttons(listOfNotNull(cancel) + made))
        sheet = open(title, content)
    }

    /** Lines to read, what went wrong for one, with Close and at most one other thing to do. */
    fun list(
        title: String, lines: List<String>, action: Choice? = null,
        headings: Set<String> = emptySet(),
    ) {
        var sheet: View? = null
        // A view for each of thousands of lines would stall the app.
        val more = lines.size - LINES
        val kept = if (more <= 0) lines else lines.take(LINES) +
            activity.resources.getQuantityString(R.plurals.and_more, more, more)
        val content = content()
        content.put(heading(title, null))
        kept.forEachIndexed { i, line ->
            if (line !in headings) return@forEachIndexed content.say(line, i == kept.lastIndex)
            content.put(activity.sheetText(line, TextStyle.GROUP)
                .apply { isAccessibilityHeading = true }, Frame.LABEL_ABOVE)
        }
        // Dragged or tapped away, unless a screen reader is on.
        val reader = activity.getSystemService(AccessibilityManager::class.java)
        val made = listOfNotNull(
            if (reader.isTouchExplorationEnabled) {
                button({ sheet }, activity.getString(R.string.close), Fill.QUIET) {}
            } else null,
            action?.let { button({ sheet }, it.label, Fill.FILLED, it.action) })
        if (made.isNotEmpty()) content.put(buttons(made))
        // Without them, the last baseline stands as far from the foot as a menu's.
        else (content.getChildAt(content.childCount - 1) as? TextView)?.let {
            it.setPadding(0, 0, 0, maxOf(0, activity.dp(Frame.END - Frame.BOTTOM) -
                it.paint.fontMetricsInt.bottom))
        }
        sheet = open(title, content)
    }

    /** Actions, one to a row, under what they are about. Their actions close the sheet. */
    fun menu(
        title: String, about: About?, entries: List<SheetItem>,
        /** Writes [title] over the entries, where nothing says what they are about. */
        heading: Boolean = false,
        /** Shows each entry's detail under its label. */
        details: Boolean = false,
    ) {
        val content = content()
        about?.let { content.put(header(it)) }
        if (heading) content.put(heading(title, null))
        entries.forEachIndexed { i, item ->
            content.put(row(item, details = details), if (i == 0 && (about != null || heading)) Frame.AFTER_HEAD else 0)
        }
        open(title, content)
    }

    /** Groups of choices, each side by side. Their actions close the sheet. */
    fun choices(
        title: String, meta: String, groups: List<Group>,
        /** Rows with a switch, under the groups. */
        switches: List<SheetItem> = emptyList(),
    ) {
        val content = content()
        content.put(heading(title, meta))
        for (group in groups) {
            content.put(activity.sheetText(group.label, TextStyle.GROUP)
                .apply {
                    isAccessibilityHeading = true
                    gapUnder(Space.HEAD)
                }, Frame.LABEL_ABOVE)
            content.put(buttons(group.items.map { item ->
                val on = item.checked == true
                PartView(activity, item.label, if (on) Fill.FILLED else Fill.CHOICE, on,
                    TextStyle.BUTTON) { item.action?.invoke() }
            }))
        }
        // Without icons beside them, they start where the headings do.
        switches.forEach { content.put(row(it, iconRoom = false), Frame.LABEL_ABOVE) }
        open(title, content)
    }

    /** A sheet of its own content; [onClose] is told once it has been dismissed. */
    fun custom(title: String, content: View, onClose: () -> Unit) {
        open(title, content)
        closed = onClose
    }

    /**
     * Something under way or just done: its title, [body] and one button, which leaves closing to
     * [pressed]. [onClose] is told once the sheet has gone.
     */
    fun panel(title: String, body: View, button: String, pressed: () -> Unit, onClose: () -> Unit) {
        val content = content()
        content.put(heading(title, null).apply {
            // A title may be a file's name, of any length.
            (getChildAt(0) as TextView).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
        })
        content.put(body, Frame.TEXT_ABOVE)
        content.put(buttons(listOf(
            PartView(activity, button, Fill.QUIET, null, TextStyle.SHEET_BUTTON, pressed))),
            Frame.TEXT_TO_BUTTONS)
        custom(title, content, onClose)
    }

    /** A sheet of its own content under its [title]. */
    fun titled(title: String, content: View) = open(title, content().apply {
        put(heading(title, null))
        put(content, Frame.AFTER_HEAD)
    })

    private fun hideKeyboard(from: View) {
        activity.getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(from.windowToken, 0)
    }

    /** [iconRoom] keeps a menu's rows in line, with an icon or without. */
    private fun row(item: SheetItem, iconRoom: Boolean = true, details: Boolean = false) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = activity.dp(Frame.ROW)
        foreground = activity.pressTint()
        isFocusable = true
        setOnClickListener { item.action?.invoke() }
        val side = activity.dp(Style.ICON)
        val icon = ImageView(activity)
        if (item.icon != 0) icon.setImageDrawable(activity.icon(item.icon))
        if (iconRoom || item.icon != 0) {
            addView(icon, LinearLayout.LayoutParams(side, side).apply {
                marginEnd = activity.dp(Frame.ICON_GAP)
            })
        }
        val words = content()
        words.put(activity.sheetText(item.label, TextStyle.ENTRY))
        item.detail?.takeIf { details }?.let {
            words.put(activity.sheetText(it, TextStyle.DETAIL))
        }
        addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        val on = item.checked
        if (on != null) {
            addView(View(activity).apply { background = Switch(activity, on) },
                activity.dp(Style.SWITCH_WIDE), activity.dp(Style.SWITCH_HIGH))
        }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className =
                    if (on == null) "android.widget.Button" else "android.widget.Switch"
                if (on == null) return
                info.isCheckable = true
                @Suppress("DEPRECATION")
                info.isChecked = on
            }
        }
    }

    private fun place(panel: View, windowInsets: WindowInsets?) {
        // A test window has no bars of its own.
        val real = windowInsets.takeUnless { BuildConfig.TEST_LABEL.isNotEmpty() && TestWindow.active }
        // The keyboard too, for a sheet with a field in it.
        val insets = real?.getInsets(WindowInsets.Type.systemBars() or
            WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        val params = panel.layoutParams as FrameLayout.LayoutParams
        params.width = if (activity.resources.configuration.screenWidthDp > Space.WIDEST)
            activity.dp(Space.WIDEST) else MATCH
        params.topMargin = (insets?.top ?: 0) + activity.dp(Frame.CLEARANCE)
        params.leftMargin = insets?.left ?: 0
        params.rightMargin = insets?.right ?: 0
        panel.layoutParams = params
        val side = activity.dp(Frame.SIDE)
        panel.setPadding(side, activity.dp(Frame.TOP), side,
            activity.dp(Frame.BOTTOM) + (insets?.bottom ?: 0))
    }

    /** The window has another size. */
    fun resized() {
        val panel = (shown as? ViewGroup)?.getChildAt(0) ?: return
        place(panel, host.rootWindowInsets)
    }

    private fun open(title: String, content: View): View {
        dismiss()
        hideKeyboard(host)
        val scrim = FrameLayout(activity).apply {
            setBackgroundColor(activity.getColor(R.color.scrim))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val panel = SheetPanel(activity, onLeaving = { release() }, onGone = { host.removeView(scrim) })
        panel.apply {
            accessibilityPaneTitle = title
            // A touch on the sheet itself is not one on the scrim.
            isClickable = true
            background = activity.topRounded(R.color.surface, Radius.SHEET)
            // Content scrolls under the handle, and to the foot of the sheet; a picture may run
            // to its sides.
            clipToPadding = false
            clipChildren = false
            addView(content)
        }
        scrim.setOnClickListener { if (shown === scrim) cancel() }
        scrim.addView(panel, FrameLayout.LayoutParams(MATCH, WRAP,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        place(panel, host.rootWindowInsets)
        // Bars and cutouts move when the phone turns.
        scrim.setOnApplyWindowInsetsListener { _, now ->
            place(panel, now)
            now
        }
        shown = scrim
        behind.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        behind.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        host.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        scrim.requestApplyInsets()
        // Part of the way down already, so that the first frame shows it.
        Motion.track("sheet", Motion.SHEET)
        Motion.enter(panel, false, activity.dp(Motion.SHEET_RISE).toFloat(), Motion.SHEET)
        return scrim
    }
}
