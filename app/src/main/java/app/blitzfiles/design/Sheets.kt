package app.blitzfiles.design

import app.blitzfiles.home.Face
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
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

/** The corner cut from the mark a sheet is about, dp aside and down. */
private const val TILE_CUT_WIDE = 5
private const val TILE_CUT_HIGH = 20
private const val SWITCH_WIDE = 44
private const val SWITCH_HIGH = 24
private const val LINES = 200
/** The tag of a sheet's buttons, which stay in sight while the rest scrolls. */
const val STICKY = "sticky"
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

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
    // The face first: the line's height is worked out from it.
    if (style.face == Face.DISPLAY) typeface = Fonts.face(context, value)
    includeFontPadding = false
    isFallbackLineSpacing = false
    val metrics = paint.fontMetricsInt
    val extra = spPx(style.line).toInt() - (metrics.descent - metrics.ascent)
    setLineSpacing(extra.toFloat(), 1f)
    // Half above the first line and half below the last, as the drawing sets a line.
    setPadding(0, extra / 2, 0, extra - extra / 2)
}

/** The mark of what a sheet is about: its extension or count on a block with one corner cut. */
@SuppressLint("ViewConstructor")
private class Tile(context: Context, private val about: About) : View(context) {
    private val tone = Tone.of(about.kind)
    private val counted = about.count > 1
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (counted) R.color.fill_on else tone.fill)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(if (counted) R.color.on_fill_on else tone.on)
        textSize = resources.displayMetrics.density * if (counted) Style.MARK else Style.TINY
        typeface = if (counted) Style.BOLD else Style.CONDENSED
        textAlign = Paint.Align.CENTER
    }
    private val shape = Path()
    var picture: Thumbnails.Thumb? = null
        set(value) {
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val unit = resources.displayMetrics.density
        shape.rewind()
        shape.moveTo(0f, 0f)
        shape.lineTo(w - TILE_CUT_WIDE * unit, 0f)
        shape.lineTo(w, TILE_CUT_HIGH * unit)
        shape.lineTo(w, h)
        shape.lineTo(0f, h)
        shape.close()
        val image = picture?.bitmap
        if (image != null) {
            canvas.save()
            canvas.clipPath(shape)
            canvas.drawBitmap(image, null, android.graphics.RectF(0f, 0f, w, h), null)
            if (picture?.video == true) PlayMark.draw(canvas, 0f, 0f, width, height)
            canvas.restore()
            return
        }
        canvas.drawPath(shape, fill)
        if (!counted && about.kind == ICON_FOLDER) {
            drawFolder(canvas, shape, ink, w * 0.2f, h * 0.27f, w * 0.6f, h * 0.48f)
            return
        }
        val mark = if (counted) about.count.toString() else markText(about.name).orEmpty()
        // Room at both sides, whatever the letters.
        val room = w - (2 * Space.SMALL + Space.TIGHT) * unit
        val wide = ink.measureText(mark)
        if (wide > room) ink.textSize *= room / wide
        canvas.drawText(mark, w / 2, h / 2 - (ink.ascent() + ink.descent()) / 2, ink)
    }
}

/** A folder of [wide] by [high] pixels, as the drawing has it: 34 by 28 with a tab. */
fun drawFolder(
    canvas: Canvas, path: Path, paint: Paint, left: Float, top: Float, wide: Float, high: Float,
) {
    path.rewind()
    path.moveTo(left, top)
    path.lineTo(left + wide * Style.FOLDER_TAB / Style.FOLDER_WIDE, top)
    path.lineTo(left + wide * Style.FOLDER_TAB_END / Style.FOLDER_WIDE, top + high * Style.FOLDER_TAB_HIGH / Style.FOLDER_HIGH)
    path.lineTo(left + wide, top + high * Style.FOLDER_TAB_HIGH / Style.FOLDER_HIGH)
    path.lineTo(left + wide, top + high)
    path.lineTo(left, top + high)
    path.close()
    canvas.drawPath(path, paint)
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
        setBackgroundColor(activity.getColor(R.color.sheet))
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
                PartView(activity, item.label, if (on) Fill.FILLED else Fill.QUIET, on,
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
        if (item.icon != 0) icon.setImageDrawable(activity.tintedIcon(item.icon))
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
                activity.dp(SWITCH_WIDE), activity.dp(SWITCH_HIGH))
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
            background = ColorDrawable(activity.getColor(R.color.sheet))
            // Content scrolls under the handle, and to the foot of the sheet; a picture may run
            // to its sides.
            clipToPadding = false
            clipChildren = false
            addView(content)
        }
        scrim.setOnClickListener { if (shown === scrim) dismiss() }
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

/**
 * What a sheet holds. Dragged down from its top, it follows the finger, and goes if let go far
 * enough down; [onLeaving] is then told at once, and [onGone] when it is off the screen.
 */
@SuppressLint("ViewConstructor")
private class SheetPanel(
    context: Context,
    private val onLeaving: () -> Unit,
    private val onGone: () -> Unit,
) : ScrollView(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.ink_soft)
    }
    private val cover = Paint().apply { color = context.getColor(R.color.sheet) }
    private var downY = 0f
    private var startY = 0f
    private var dragging = false
    private var leaving = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (leaving) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> Motion.hold()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Motion.release()
        }
        return super.dispatchTouchEvent(event)
    }

    private fun arm(event: MotionEvent) {
        downY = event.rawY
        startY = translationY
        dragging = false
    }

    private fun pulls(event: MotionEvent) = scrollY == 0 && event.rawY - downY > slop

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) arm(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE && pulls(event)) dragging = true
        return dragging || super.onInterceptTouchEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> arm(event)
            MotionEvent.ACTION_MOVE -> {
                if (pulls(event)) dragging = true
                if (dragging) {
                    translationY = maxOf(0f, startY + event.rawY - downY - slop)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                dragging = false
                if (translationY > height * Motion.SHEET_DISMISS) leave() else back()
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                back()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun back() = Motion.settle(this, false, Motion.SHEET)

    private fun leave() {
        leaving = true
        onLeaving()
        Motion.forget(this)
        Motion.track("sheetAway", Motion.SHEET)
        if (!Motion.on) return onGone()
        animate().translationY(height.toFloat()).setDuration(Motion.SHEET)
            .setInterpolator(Motion.ease).withEndAction(onGone).start()
    }

    override fun onDetachedFromWindow() {
        Motion.forget(this)
        super.onDetachedFromWindow()
    }

    /** Holds the buttons at the foot of the sheet while there is more below them. */
    private fun pin() {
        val content = getChildAt(0) as? ViewGroup ?: return
        val buttons = content.findViewWithTag<View>(STICKY) ?: return
        val foot = scrollY + height - paddingBottom
        buttons.translationY = minOf(0, foot - (content.top + buttons.bottom)).toFloat()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        pin()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        pin()
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        // Nothing shows below buttons that are held.
        val content = getChildAt(0) as? ViewGroup
        if (content?.findViewWithTag<View>(STICKY)?.translationY?.let { it < 0 } == true) {
            canvas.drawRect(0f, (scrollY + height - paddingBottom).toFloat(), width.toFloat(),
                (scrollY + height).toFloat(), cover)
        }
        val wide = context.dp(Frame.HANDLE_WIDE)
        val tall = context.dp(Frame.HANDLE_HIGH).toFloat()
        // Covers what has scrolled up to the handle.
        if (scrollY > 0) {
            canvas.drawRect(0f, scrollY.toFloat(), width.toFloat(),
                scrollY + context.dp(Frame.CLEARANCE).toFloat(), cover)
        }
        val top = scrollY + context.dp(Frame.HANDLE_AT).toFloat()
        canvas.drawRoundRect((width - wide) / 2f, top, (width + wide) / 2f, top + tall,
            tall / 2, tall / 2, handle)
    }
}
