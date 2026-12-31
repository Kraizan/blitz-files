package app.blitzfiles.browse

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Paint
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.testBanner
import app.blitzfiles.design.About
import app.blitzfiles.design.CountingFrame
import app.blitzfiles.design.Fill
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Group
import app.blitzfiles.design.MessageView
import app.blitzfiles.design.Motion
import app.blitzfiles.design.PartView
import app.blitzfiles.design.PartsRow
import app.blitzfiles.design.SheetItem
import app.blitzfiles.design.Sheets
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.gapUnder
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.listWidth
import app.blitzfiles.design.showItems
import app.blitzfiles.design.tintedIcon
import app.blitzfiles.design.title
import app.blitzfiles.ops.Look
import app.blitzfiles.ops.NameField
import app.blitzfiles.ops.textButton
import app.blitzfiles.search.SearchBar
import kotlin.math.ceil


private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
/** With the keyboard open, under this many dp the header goes, and under [CHIPS_GO] the chips. */
private const val HEADER_GOES = 420
private const val CHIPS_GO = 300

/** One line of soft text. A new text redraws this line only: it never asks for a layout. */
class SoftLine(context: Context) : View(context) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, Style.DETAIL, resources.displayMetrics)
        fontFeatureSettings = "tnum"
        color = context.getColor(R.color.ink_soft)
    }

    var text = ""
        set(value) {
            if (field == value) return
            field = value
            contentDescription = value
            // At the end of the path's line it is only as wide as its words.
            if (layoutParams?.width == ViewGroup.LayoutParams.WRAP_CONTENT && (wide() != measuredWidth || isInLayout)) {
                requestLayout()
            }
            invalidate()
        }

    private fun wide() = ceil(paint.measureText(text)).toInt() + paddingLeft + paddingRight

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val line = ceil(paint.fontSpacing).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(wide(), widthMeasureSpec), line)
    }

    override fun getBaseline() = paddingTop - paint.fontMetricsInt.ascent

    override fun onDraw(canvas: Canvas) {
        canvas.drawText(text, paddingLeft.toFloat(), baseline.toFloat(), paint)
    }
}

/** The tag of what scrolls in a cover, which keeps its foot clear of what lies over it. */
const val COVERED_TAG = "clear of the foot"

/** The tag of a dock bar whose first thing is an icon button. */
const val LEADS_WITH_ICON = "leads with icon"

/**
 * The dock, and above it home or the list under its title. What only the list needs is made when
 * it is first needed.
 */
class BrowserViews(
    private val activity: Activity,
    /** The clear button was pressed with nothing to clear. */
    private val onLeaveSearch: () -> Unit,
    private val onPath: (dir: ByteArray, current: Boolean) -> Unit,
    private val onMenu: () -> Unit,
    private val onSort: () -> Unit,
    private val onGrid: () -> Unit,
) {
    val title: TextView get() = header.title

    fun titleText() = header.title.text.toString()

    val line get() = header.line

    private var sortButton: ImageButton? = null
    private var gridButton: ImageButton? = null
    private var gridIcon = 0

    /**
     * The buttons beside the title: sort, and the switch between list and grid. [grid] is what
     * the list shows now, or null where there is no choice.
     */
    fun showTools(sort: Boolean, grid: Boolean?) {
        if (!headerParts.isInitialized()) return
        // With no choice to offer, as while selecting, the list is as it was: the header must
        // keep its height.
        val cells = grid ?: (listPart.isInitialized() && list.layoutManager is GridLayoutManager)
        header.inset = activity.dp(if (cells) CELL_INSET else ROW_INSET)
        if (sort || sortButton != null) {
            val button = sortButton
                ?: header.tool(R.drawable.ic_sort, R.string.sort_by, onSort).also {
                    sortButton = it
                    // Before the grid button, after the title.
                    header.row.removeView(it)
                    header.row.addView(it, gridButton?.let(header.row::indexOfChild)
                        ?: header.row.childCount)
                }
            button.visibility = if (sort) View.VISIBLE else View.GONE
        }
        if (grid == null) {
            gridButton?.visibility = View.GONE
            return
        }
        val button = gridButton
            ?: header.tool(R.drawable.ic_grid, R.string.view_grid, onGrid).also { gridButton = it }
        val icon = if (grid) R.drawable.ic_list else R.drawable.ic_grid
        if (icon != gridIcon) {
            gridIcon = icon
            button.setImageDrawable(activity.tintedIcon(icon))
            button.contentDescription =
                activity.getString(if (grid) R.string.view_list else R.string.view_grid)
        }
        button.visibility = View.VISIBLE
    }

    private var closeButton: View? = null

    /** While something is selected, the title gets a button that drops the selection. */
    fun showSelectionHeader(selecting: Boolean, onClear: () -> Unit) {
        if (!selecting && closeButton == null) return
        val row = header.row
        val title = header.title
        val button = closeButton
            ?: activity.iconButton(R.drawable.ic_close, R.string.clear_selection, onClear).also {
                closeButton = it
                row.addView(it, 0, LinearLayout.LayoutParams(
                    activity.dp(Space.TOUCH), activity.dp(Space.TOUCH))
                    .apply { marginStart = activity.dp(Space.BUTTON_EDGE) })
            }
        button.visibility = if (selecting) View.VISIBLE else View.GONE
        header.indented = selecting
        val start = activity.dp(if (selecting) Space.SMALL else Space.EDGE)
        title.setPaddingRelative(start, title.paddingTop, title.paddingEnd, 0)
        // A title of two lines gives way to one of one: the list stays put all the same.
        title.minHeight = if (selecting) maxOf(title.minHeight, title.height) else 0
        // The path keeps its room and the strip stays, dimmed, so that the list stays put.
        header.path.visibility = if (selecting) View.INVISIBLE else View.VISIBLE
        strip?.alpha = if (selecting) Style.DIMMED else 1f
        title.accessibilityLiveRegion =
            if (selecting) View.ACCESSIBILITY_LIVE_REGION_POLITE
            else View.ACCESSIBILITY_LIVE_REGION_NONE
    }

    private val headerParts = lazy(LazyThreadSafetyMode.NONE) {
        ScreenHeader(activity).apply {
            // Under a test build's label.
            column.addView(this, if (testBanner == null) 0 else 1,
                LinearLayout.LayoutParams(MATCH, WRAP))
            capped(this)
        }
    }
    private val header by headerParts

    private var pathLine: PathLine? = null
    private var strip: Blocks? = null
    private var stripDir: ByteArray? = null

    /** The path of [dir] under the title, and a strip for its shares if it [hasFiles]. */
    fun showPath(root: ByteArray, dir: ByteArray?, hasFiles: Boolean) {
        if (dir == null) {
            pathLine?.visibility = View.GONE
            strip?.visibility = View.GONE
            return
        }
        val path = pathLine ?: PathLine(activity, onPath).also {
            pathLine = it
            header.path.addView(it, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        // At the top of storage the path would only say the title again.
        val top = Volumes.of(dir)?.root ?: root
        path.visibility = if (dir.contentEquals(top)) View.GONE else View.VISIBLE
        path.show(top, dir)
        if (!hasFiles) {
            strip?.visibility = View.GONE
            return
        }
        val shares = strip ?: Blocks(activity).also {
            strip = it
            header.under.addView(it, FrameLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = activity.dp(Space.TIGHT)
            })
        }
        shares.visibility = View.VISIBLE
        if (!dir.contentEquals(stripDir)) {
            stripDir = dir
            shares.parts = emptyList()
        }
    }

    /** Fills the strip in, if it is still [dir]'s. */
    fun showParts(dir: ByteArray, parts: List<Part>) {
        if (dir.contentEquals(stripDir)) strip?.parts = parts
    }

    /** Makes the header ahead of the first folder, out of sight. */
    fun prepareHeader() {
        if (headerParts.isInitialized()) return
        header.visibility = View.GONE
    }

    val headerShown get() = headerParts.isInitialized() && header.visibility == View.VISIBLE

    fun showHeader(shown: Boolean) {
        headerWanted = shown
        if (shown && tight == 0) header.visibility = View.VISIBLE
        else if (headerParts.isInitialized()) header.visibility = View.GONE
    }

    val searchField = NameField(activity).apply {
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        id = R.id.search_field
        setHint(R.string.search_hint)
        contentDescription = activity.getString(R.string.search_hint)
        textSize = Style.BODY
        setTextColor(activity.getColor(R.color.ink))
        setHintTextColor(activity.getColor(R.color.ink_soft))
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        // The activity keeps the query itself, so that restoring it happens in one place.
        isSaveEnabled = false
    }

    val layout get() = list.layoutManager as LinearLayoutManager

    /** Swaps between one column and several. The rows go back to the pool. */
    fun setGrid(grid: Boolean) {
        if (grid == list.layoutManager is GridLayoutManager) return
        val side = if (grid) activity.gridSide() else 0
        list.setPadding(side, 0, side, covered)
        val width = if (list.width > 0) list.width else activity.listWidth()
        list.layoutManager =
            if (grid) TimedGridLayoutManager(activity, width) else TimedLayoutManager(activity)
    }

    private val listPart = lazy(LazyThreadSafetyMode.NONE) {
        RecyclerView(activity).apply {
            id = R.id.file_list
            layoutManager = TimedLayoutManager(activity)
            setHasFixedSize(true)
            clipToPadding = false
            itemAnimator = null
            // Enough for a screenful, so that switching lists reuses rows instead of making them.
            recycledViewPool.setMaxRecycledViews(FileListAdapter.ROW, 32)
            recycledViewPool.setMaxRecycledViews(FileListAdapter.CELL, 48)
            // Under whatever is showing, until showList.
            visibility = View.GONE
            body.addView(this, 0, FrameLayout.LayoutParams(MATCH, MATCH))
            capped(this)
        }
    }
    val list by listPart

    private var home: View? = null
    var homeShown = false
        private set

    fun showHome(view: View) {
        if (home == null) {
            home = view
            body.addView(view, 0, FrameLayout.LayoutParams(MATCH, MATCH))
            capped(view)
        }
        homeShown = true
        view.visibility = View.VISIBLE
        if (listPart.isInitialized()) list.visibility = View.GONE
        showMessage(null)
        front?.let(::hideBehind)
        arrangeSearch()
        cover()
    }

    /** Set while searching: what a tap on home, dimmed under the search, does. */
    var searchOverHome: (() -> Unit)? = null
        set(value) {
            if (field == null && value != null) homeHeight = if (homeShown) body.height else 0
            field = value
            arrangeSearch()
        }

    /** Home's height before the search brought the keyboard and the chips. */
    private var homeHeight = 0
    private var homeDimmed = false

    /**
     * Home stays as it is while searching: it keeps its height, and the chips, the dock and the
     * keyboard rise over it, with a scrim.
     */
    private fun arrangeSearch() {
        val view = home ?: return
        val tap = searchOverHome.takeIf { homeShown && homeHeight > 0 }
        if (tap == null && !homeDimmed) return
        homeDimmed = tap != null
        val tall = if (tap == null) MATCH else homeHeight
        view.layoutParams = FrameLayout.LayoutParams(MATCH, tall)
        // Home now reaches under the dock.
        column.clipChildren = tap == null
        showVeil(tap)
        veil?.layoutParams = FrameLayout.LayoutParams(MATCH, tall)
    }

    fun showList() {
        homeShown = false
        home?.visibility = View.GONE
        list.visibility = View.VISIBLE
        // Room kept for a message that has since left goes with the new contents.
        if (list.paddingBottom != covered) {
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, covered)
        }
        front?.let(::hideBehind)
        arrangeSearch()
    }

    /** Lays [view] over the list, under anything added later. */
    fun addAboveList(view: View, params: FrameLayout.LayoutParams) {
        body.addView(view, body.indexOfChild(list) + 1, params)
    }

    /** The height the list has, or will have when first shown. */
    val bodyHeight get() = body.height

    private var chips: View? = null

    /** Whether a finger is on the screen's content. */
    var touching = false
        private set

    /** Puts [view] just above the dock, or takes it away. */
    fun showChips(view: View?) {
        if (view === chips) return
        chips?.let(column::removeView)
        chips = view
        if (view != null) {
            view.translationY = 0f
            column.addView(view, column.indexOfChild(dock), LinearLayout.LayoutParams(MATCH, WRAP))
            capped(view)
            view.visibility = if (tight < 2) View.VISIBLE else View.GONE
            Motion.track("chips", Motion.SMALL)
            Motion.enter(view, true, activity.dp(Motion.SHIFT).toFloat(), Motion.SMALL)
        }
    }

    private val messagePart = lazy(LazyThreadSafetyMode.NONE) {
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(Space.EDGE), activity.dp(Space.EDGE * 2), activity.dp(Space.EDGE),
                activity.dp(Space.EDGE))
            visibility = View.GONE
            addView(messageLine.value, LinearLayout.LayoutParams(MATCH, WRAP))
            body.addView(this, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))
            capped(this)
            front?.bringToFront()
        }
    }
    private val message by messagePart
    private val messageLine = lazy(LazyThreadSafetyMode.NONE) {
        TextView(activity).apply {
            textSize = Style.BODY
            setTextColor(activity.getColor(R.color.ink_soft))
            gravity = Gravity.CENTER_HORIZONTAL
            setLineSpacing(0f, 1.15f)
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }
    private var messageText = 0

    private val body = FrameLayout(activity)

    private val searchBar = SearchBar(activity, searchField, onLeaveSearch)

    private val menuButton = activity.iconButton(R.drawable.ic_more, R.string.menu, onMenu).apply {
        id = R.id.menu_button
    }

    private val searchRow = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(searchBar, LinearLayout.LayoutParams(0, WRAP, 1f)
            .apply { marginEnd = activity.dp(Frame.FIELD_GAP) })
        addView(menuButton, LinearLayout.LayoutParams(
            activity.dp(Frame.DOCK_BUTTON), activity.dp(Frame.DOCK_BUTTON)))
    }

    fun showClear(shown: Boolean) = searchBar.setHasText(shown)

    private val dock = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(searchRow, LinearLayout.LayoutParams(MATCH, WRAP))
        // Home stays behind it while searching.
        setBackgroundColor(activity.getColor(R.color.background))
        setPadding(activity.dp(Frame.DOCK_START), activity.dp(Space.SMALL), activity.dp(Frame.DOCK_END),
            activity.dp(Space.TIGHT))
    }

    private var dockBar: View? = null

    /** In place of the field where there is nothing to dock, as over an empty recycle bin. */
    val noBar = View(activity)

    /** Puts [bar] where the search field is, or brings the field back. */
    fun setDockBar(bar: View?) {
        if (bar === dockBar) return
        dockBar?.let(dock::removeView)
        dockBar = bar
        // A bar of buttons ends as far from the side as it starts; the field's row has the
        // menu button, whose icon stands in by itself.
        if (bar != null) dock.addView(bar, LinearLayout.LayoutParams(
            // A plain view would take all the height there is, and leave the screen none.
            MATCH, Space.dockRow(bar === noBar, WRAP))
            .apply {
                marginEnd = activity.dp(Frame.DOCK_START - Frame.DOCK_END)
                // A bar that leads with an icon button: its icon stands where the header's
                // does, not the button's empty edge.
                if (bar?.tag == LEADS_WITH_ICON) {
                    marginStart = activity.dp(Space.BUTTON_EDGE - Frame.DOCK_START)
                }
            })
        searchRow.visibility = if (bar == null) View.VISIBLE else View.GONE
        dockPadding()
        // The new row rises; the old one has gone.
        Motion.track("dock", Motion.DOCK)
        Motion.enter(bar ?: searchRow, false, activity.dp(Motion.DOCK_RISE).toFloat(), Motion.DOCK)
    }

    private val contents get() = listOfNotNull(
        home?.takeIf { it.visibility == View.VISIBLE },
        if (listPart.isInitialized() && list.visibility == View.VISIBLE) list else null,
        if (headerShown) header else null,
        emptyPart.takeIf { it.isInitialized() }?.value?.takeIf { it.visibility == View.VISIBLE },
    )

    /** New content, already in place, slides in: from the right, or going back from the left. */
    fun slideContent(back: Boolean) {
        val ms = if (back) Motion.BACK else Motion.OPEN
        val shift = activity.dp(Motion.SHIFT) * if (back) -1f else 1f
        Motion.track(if (back) "back" else "open", ms)
        contents.forEach { Motion.enter(it, true, shift, ms) }
    }

    /** The content follows the back gesture, [progress] of the way. */
    fun dragContent(progress: Float) {
        if (!Motion.on) return
        val shift = activity.dp(Motion.SHIFT) * progress
        contents.forEach {
            it.animate().cancel()
            it.translationX = shift
        }
    }

    /** The back gesture ended. */
    fun settleContent() = contents.forEach { Motion.settle(it, true, Motion.BACK) }

    private var overlay: View? = null
    private val front get() = page ?: overlay

    /** Covers home and the list with [view], or takes away what covers them. */
    fun showOverlay(view: View?) {
        if (view === overlay) return
        hideSheet()
        overlay?.let(body::removeView)
        overlay = view
        if (view != null) {
            centred(view)
            body.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
            cover()
        }
        hideBehind(front)
    }

    private var veil: View? = null

    /** Dims what is above the dock while the dock asks for a name; a tap there calls [onTap]. */
    fun showVeil(onTap: (() -> Unit)?) {
        veil?.let(body::removeView)
        veil = null
        if (onTap != null) {
            veil = View(activity).apply {
                setBackgroundColor(activity.getColor(R.color.scrim))
                contentDescription = activity.getString(R.string.cancel)
                setOnClickListener { onTap() }
                body.addView(this, FrameLayout.LayoutParams(MATCH, MATCH))
            }
        }
        hideBehind(veil ?: front)
    }

    private val testBanner = activity.testBanner()

    /** Over the list, the same distance from both sides of the screen. */
    val notes = MessageView(activity).apply {
        onCovers = { height -> post { noted = height; cover() } }
    }
    /** The message, and under it the audio player once there is one. */
    private val messageHolder = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(notes, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            marginStart = activity.dp(Space.EDGE)
            marginEnd = activity.dp(Space.EDGE)
        })
    }

    private var noted = 0
    private var played = 0

    fun addPlayer(player: View) {
        player.addOnLayoutChangeListener { view, _, top, _, bottom, _, _, _, _ ->
            val height = if (view.visibility == View.VISIBLE)
                bottom - top + activity.dp(Space.SMALL) else 0
            if (height != played) view.post { played = height; cover() }
        }
        // The whole width, over the menu button's column too: the title needs the room.
        messageHolder.addView(player, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = activity.dp(Space.SMALL)
            marginStart = activity.dp(Space.EDGE)
            marginEnd = activity.dp(Space.EDGE)
        })
    }

    /** A view that is gone is laid out no more. */
    fun playerGone() {
        played = 0
        cover()
    }

    /** What the lists keep free at their foot, so that the last row can be reached. */
    private var covered = 0

    private fun cover() {
        covered = noted + played
        if (emptyPart.isInitialized()) emptyPart.value.setPadding(0, 0, 0, covered)
        // The player stays, so home ends above it. A message passes, so home only scrolls clear.
        home?.let { shown ->
            val scroll = shown as? ScrollView ?: return@let
            if (noted >= scroll.paddingBottom || scroll.canScrollVertically(1) ||
                !scroll.canScrollVertically(-1)) {
                scroll.clipToPadding = false
                scroll.setPadding(0, 0, 0, noted)
            }
        }
        home?.let { shown ->
            val params = shown.layoutParams as? ViewGroup.MarginLayoutParams
            if (params != null && params.bottomMargin != played) {
                params.bottomMargin = played
                shown.layoutParams = params
            }
        }
        if (listPart.isInitialized()) pad(list)
        (front as? ViewGroup)?.findViewWithTag<View>(COVERED_TAG)?.setPadding(0, 0, 0, covered)
        (front as? ViewGroup)?.let { open ->
            for (i in 0 until open.childCount) (open.getChildAt(i) as? RecyclerView)?.let(::pad)
        }
    }

    private fun pad(list: RecyclerView) {
        if (list.paddingBottom == covered) return
        // Taken away under a list at its end, the room would make the rows move down.
        if (covered < list.paddingBottom && !list.canScrollVertically(1) &&
            list.canScrollVertically(-1)) return
        list.clipToPadding = false
        list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, covered)
    }

    /** The lists, and the message over their foot. */
    private val under = FrameLayout(activity)

    private val column = object : LinearLayout(activity) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            // Before the views see the lift, so that what it starts can move.
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    Motion.hold()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    Motion.release()
                }
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        // Takes the first focus, so that only a tap on the search field starts a search.
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false
        testBanner?.let { addView(it, LinearLayout.LayoutParams(MATCH, WRAP)) }
        under.addView(body, FrameLayout.LayoutParams(MATCH, MATCH))
        under.addView(messageHolder, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        addView(under, LinearLayout.LayoutParams(MATCH, 0, 1f))
        addView(dock, LinearLayout.LayoutParams(MATCH, WRAP))
        setOnApplyWindowInsetsListener { view, insets ->
            // The viewer hides the phone's bars; what is under it stays as it is.
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            // A sheet's keyboard is the sheet's: what is behind it keeps its size.
            val keyboard = if (sheets.showing) Insets.NONE
                else insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, 0)
            dockBottom = maxOf(bars.bottom, keyboard.bottom)
            dockPadding()
            fitKeyboard(view.height - bars.top - keyboard.bottom, keyboard.bottom > 0)
            WindowInsets.CONSUMED
        }
        setWindowInsetsAnimationCallback(FollowKeyboard())
    }

    /** What the navigation bar or the keyboard takes under the dock. */
    private var dockBottom = 0

    private fun dockPadding() {
        // With nothing in it, a message's foot is where the field's is elsewhere.
        val empty = dockBar === noBar
        dock.setPadding(activity.dp(Frame.DOCK_START), if (empty) 0 else activity.dp(Space.SMALL),
            activity.dp(Frame.DOCK_END), activity.dp(Space.TIGHT) + dockBottom)
    }

    /** Where the keyboard leaves little room, the results get the header's, and the chips'. */
    private fun fitKeyboard(room: Int, open: Boolean) {
        val next = if (!open || !searching || room <= 0) 0
            else if (room < activity.dp(CHIPS_GO)) 2 else if (room < activity.dp(HEADER_GOES)) 1 else 0
        if (next == tight) return
        tight = next
        if (headerParts.isInitialized()) {
            header.visibility = if (headerWanted && tight == 0) View.VISIBLE else View.GONE
        }
        chips?.visibility = if (tight < 2) View.VISIBLE else View.GONE
    }

    private var tight = 0
    private var headerWanted = false

    /** Lists, the header, messages and the dock stop growing; all share one centre line. */
    private fun capped(view: View) {
        val params = view.layoutParams ?: return
        val width = activity.resources.configuration.screenWidthDp
        params.width = if (width > Space.WIDEST) activity.dp(Space.WIDEST) else MATCH
        when (params) {
            is FrameLayout.LayoutParams -> params.gravity =
                (params.gravity.takeIf { it != -1 } ?: Gravity.TOP) and
                    Gravity.VERTICAL_GRAVITY_MASK or Gravity.CENTER_HORIZONTAL
            is LinearLayout.LayoutParams -> params.gravity = Gravity.CENTER_HORIZONTAL
        }
        view.layoutParams = params
    }

    /** What covers the list keeps its ground to the sides, and its content with the list's. */
    private fun centred(view: View) {
        val side = activity.dp(Space.side(activity.resources.configuration.screenWidthDp))
        view.setPadding(side, view.paddingTop, side, view.paddingBottom)
    }

    /** The window has another size. */
    fun resized() {
        capped(dock)
        capped(messageHolder)
        if (headerParts.isInitialized()) capped(header)
        chips?.let(::capped)
        if (messagePart.isInitialized()) capped(message)
        if (listPart.isInitialized()) {
            capped(list)
        }
        home?.let(::capped)
        overlay?.let(::centred)
        page?.let(::centred)
        sheets.resized()
    }

    /** All of the app, with room over it for a sheet. */
    val root = CountingFrame(activity).apply {
        addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    val sheets: Sheets = Sheets(activity, root, column)

    init {
        capped(dock)
        capped(messageHolder)
    }
    val sheetShown get() = sheets.showing

    fun hideSheet() = sheets.dismiss()

    /** A sheet's entry: the sheet goes, and then it acts. */
    fun sheetItem(label: Int, icon: Int, checked: Boolean? = null, action: () -> Unit) =
        SheetItem(activity.getString(label), checked, single = false, icon = icon) {
            hideSheet()
            action()
        }

    /** Lays the viewer's [layer] over all but sheets. The message goes with it. */
    fun cover(layer: View) {
        if (layer.parent == null) root.addView(layer, FrameLayout.LayoutParams(MATCH, MATCH))
        sheets.behind = layer as ViewGroup
        column.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        column.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        layer.requestApplyInsets()
        if (messageHolder.parent !== layer) {
            (messageHolder.parent as ViewGroup).removeView(messageHolder)
            (layer as ViewGroup).addView(messageHolder,
                FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        }
    }

    /** How far the message stands above the viewer's foot, pixels. */
    fun messagesAbove(foot: Int) {
        val params = messageHolder.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.bottomMargin == foot) return
        params.bottomMargin = foot
        messageHolder.layoutParams = params
    }

    /** The viewer is leaving: the app is in reach again, and has its message back. */
    fun uncover() {
        sheets.behind = column
        column.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        column.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        (messageHolder.parent as ViewGroup).removeView(messageHolder)
        under.addView(messageHolder, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        capped(messageHolder)
    }

    fun remove(layer: View) = root.removeView(layer)

    /** A passing message. */
    fun say(text: CharSequence) = notes.say(text)

    fun say(message: Int) = say(activity.getString(message))

    fun hideKeyboard() {
        activity.getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(searchField.windowToken, 0)
    }

    /** The keyboard's way into the list and the rest, once the name field has gone. */
    fun takeFocus() {
        column.requestFocus()
    }

    /**
     * The layout takes its final size at once. This slides the dock and chips along with the
     * keyboard, without laying anything out again.
     */
    private inner class FollowKeyboard :
        WindowInsetsAnimation.Callback(DISPATCH_MODE_STOP) {
        private var before = 0
        private var travel = 0

        override fun onPrepare(animation: WindowInsetsAnimation) {
            before = dock.paddingBottom
        }

        override fun onStart(
            animation: WindowInsetsAnimation, bounds: WindowInsetsAnimation.Bounds,
        ): WindowInsetsAnimation.Bounds {
            Motion.track("keyboard", animation.durationMillis)
            travel = dock.paddingBottom - before
            move(travel.toFloat())
            return bounds
        }

        override fun onProgress(
            insets: WindowInsets, running: MutableList<WindowInsetsAnimation>,
        ): WindowInsets {
            val keyboard = running.firstOrNull { it.typeMask and WindowInsets.Type.ime() != 0 }
            if (keyboard != null) move(travel * (1 - keyboard.interpolatedFraction))
            return insets
        }

        override fun onEnd(animation: WindowInsetsAnimation) = move(0f)

        private fun move(by: Float) {
            dock.translationY = by
            messageHolder.translationY = by
            chips?.translationY = by
        }
    }

    fun setSearching(next: Boolean) {
        searching = next
        searchBar.setSearching(next)
        if (!next) fitKeyboard(0, false)
    }

    private var searching = false

    private val emptyPart = lazy(LazyThreadSafetyMode.NONE) {
        EmptyState(activity).apply {
            visibility = View.GONE
            setPadding(0, 0, 0, covered)
            body.addView(this, FrameLayout.LayoutParams(MATCH, MATCH))
            front?.bringToFront()
        }
    }

    /**
     * The screen for an empty place, or with null neither it nor a message. [onClear] adds a
     * button that clears the search filters.
     */
    fun showEmpty(empty: Empty?, onClear: (() -> Unit)? = null) {
        if (empty == null) return showMessage(null)
        showMessage(null)
        emptyPart.value.show(empty, R.string.clear_filters, onClear)
        emptyPart.value.visibility = if (front == null) View.VISIBLE else View.INVISIBLE
    }

    /** A plain line, as for loading and errors. */
    fun showMessage(@StringRes text: Int?) {
        if (emptyPart.isInitialized()) emptyPart.value.visibility = View.GONE
        if (text == null && !messagePart.isInitialized()) return
        if (text != null) {
            message
            if (text != messageText) {
                messageText = text
                messageLine.value.setText(text)
            }
        }
        val appears = text != null && message.visibility != View.VISIBLE
        message.visibility = if (text == null) View.GONE else View.VISIBLE
        if (appears) {
            Motion.track("message", Motion.SMALL)
            Motion.enter(message, false, activity.dp(Motion.MESSAGE_RISE).toFloat(), Motion.SMALL)
        }
    }

    /** A menu in a sheet. */
    fun showMenu(@StringRes title: Int, about: About?, entries: List<SheetItem>) =
        sheets.menu(activity.getString(title), about, entries)

    /** Where home was scrolled to when something covered it. */
    private var homeScroll = -1

    /**
     * A cover without the dock leaves home more room, and so less to scroll: home would come back
     * short of where it was. Its place is set again before the first frame that shows it.
     */
    private fun keepHomeScroll(covered: Boolean) {
        val view = home ?: return
        if (covered) {
            if (homeScroll < 0 && homeShown) homeScroll = view.scrollY
            return
        }
        val at = homeScroll
        homeScroll = -1
        if (at < 0 || !homeShown) return
        view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                view.scrollY = at
                return true
            }
        })
    }

    /** TalkBack should reach [front] only, or everything if there is nothing in front. */
    private fun hideBehind(front: View?) {
        // What an opaque cover hides is not drawn either.
        val covered = this.front != null
        keepHomeScroll(covered)
        val under = listOfNotNull(home, if (listPart.isInitialized()) list else null,
            if (emptyPart.isInitialized()) emptyPart.value else null)
        for (view in under) {
            if (view.visibility != View.GONE) {
                view.visibility = if (covered) View.INVISIBLE else View.VISIBLE
            }
        }
        for (i in 0 until body.childCount) {
            val child = body.getChildAt(i)
            if (child === front) continue
            child.importantForAccessibility =
                if (front == null) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    private var page: ScrollView? = null
    val pageShown get() = page != null

    /** Covers the list with a titled page, or brings the one shown up to date. */
    fun showPage(@StringRes title: Int, entries: List<SheetItem>, groups: List<Group>) {
        val shown = page ?: ScrollView(activity).apply {
            setBackgroundColor(activity.getColor(R.color.background))
            // Keeps touches off what is underneath.
            isClickable = true
            val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            column.addView(ScreenHeader(activity).apply {
                titleOnly()
                this.title.id = View.NO_ID
                this.title.title(activity.getString(title))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
            repeat(2) {
                column.addView(LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL },
                    LinearLayout.LayoutParams(MATCH, WRAP))
            }
            addView(column)
            page = this
            hideBehind(this)
            centred(this)
            body.addView(this, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        val column = shown.getChildAt(0) as LinearLayout
        showGroups(column.getChildAt(1) as LinearLayout, groups)
        showItems(activity, column.getChildAt(2) as LinearLayout, entries)
    }

    /** Choices of one, each set side by side under its name, as the sort sheet has them. */
    private fun showGroups(into: LinearLayout, groups: List<Group>) {
        into.removeAllViews()
        val side = activity.dp(Space.EDGE)
        for (group in groups) {
            into.addView(TextView(activity).apply {
                text = group.label
                textSize = Style.DETAIL
                typeface = Style.BOLD
                setTextColor(activity.getColor(R.color.ink_soft))
                setPadding(side, activity.dp(Space.MID), side, 0)
                gapUnder(Space.HEAD)
                isAccessibilityHeading = true
            })
            into.addView(PartsRow(activity).apply {
                group.items.forEach { item ->
                    val on = item.checked == true
                    addView(PartView(activity, item.label, if (on) Fill.FILLED else Fill.QUIET, on,
                        Style.SECONDARY) { item.action?.invoke() })
                }
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                marginStart = side
                marginEnd = side
            })
        }
    }

    fun hidePage() {
        val shown = page ?: return
        page = null
        body.removeView(shown)
        hideBehind(front)
    }
}
