package app.blitzfiles.view.text

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.OverScroller
import android.widget.Toast
import app.blitzfiles.R
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.Work
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.design.spPx
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.ceil

// Table measures, dp.
private const val CELL_MOST = 240
private const val CELL_PAD_X = 8
private const val CELL_PAD_Y = 6
private const val RULE = 1

/** A file with more screens of rows than this gets the fast-scroll handle. */
private const val THUMB_SCREENS = 4
/** How much of a screen a screen reader's scroll moves. */
private const val PAGE_SHARE = 0.9f
/** How often the count is reported while lines are counted. */
private const val COUNT_EVERY_MS = 100L
private const val MAX_COPY_CHARS = 200_000
private const val DEFAULT_HZ = 60f
private const val SLASH = '/'.code.toByte()

private const val AXIS_NONE = 0
private const val AXIS_DOWN = 1
private const val AXIS_SIDE = 2
private const val NO_ROW = -1L
/** Further below a row's top than any row is high: the end of the file. */
private const val PAST_END = 1_000_000f

/**
 * A text file or table that fills its space, whatever its size. Only the rows near the screen are
 * read and laid out, off the main thread. Call [open], and [close] when done with it.
 */
class TextContentView(context: Context) : View(context), SelectionHost, AccessHost {
    var onTap: () -> Unit = {}
    /** The count of lines and the encoding, again as the count grows. */
    var onInfo: (String) -> Unit = {}
    /** Why the file can't be shown, in words for the user. */
    var onFailed: (String) -> Unit = {}

    /** The "Wrap lines" switch; remembered. Tables ignore it. */
    var wrap: Boolean = Prefs.textWrap(context)
        set(on) {
            if (field == on) return
            pin(0f)
            field = on
            side = 0f
            Prefs.setTextWrap(context, on)
            restyle()
        }

    /** It reads as rows and columns, which don't wrap. */
    val isTable get() = info?.table == true

    private var sizeSp = Prefs.textSize(context, TEXT_SIZE_DEFAULT)
    private var session = 0
    private var document: TextDocument? = null
    private var kind = TextKind.PROSE
    private var info: TextInfo? = null
    private var generation = 0
    private var digits = 0

    private val store = RowStore(::arrived)
    private val place = TextPlace(::heightOf)
    private var side = 0f
    private val columnWidths = FloatArray(MAX_COLUMNS)
    private var columns = 0
    private var widest = 0f
    private var measuredFor = 0

    // What stays put on screen while the text is laid out anew.
    private var pinRow = NO_ROW
    private var pinShare = 0f
    private var pinY = 0f
    /** The handle was taken to the bottom: stays there as real heights replace estimates. */
    private var atEnd = false

    private val stats = TextStats()
    private val thumb = TextThumb(this)
    private val selection = TextSelection(this, this)
    private val access = TextAccess(this, this)
    private val scroller = OverScroller(context)
    private var flingY = 0
    private var flingAxis = AXIS_NONE
    private var axis = AXIS_NONE
    private var pinched = false
    private var seekTo = NO_ROW
    private var seeking = false

    private val edge = context.dp(Space.EDGE)
    private val topPad = context.dp(Space.SMALL)
    private val gutterGap = context.dp(Space.MID)
    private val rule = context.dp(RULE)
    private val rulePaint = Paint().apply { color = context.getColor(R.color.ink_soft) }
    private val bounds = Rect()

    init {
        setBackgroundColor(context.getColor(R.color.background))
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun drawEmpty(canvas: Canvas) {
        val words = context.getString(R.string.text_empty)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(R.color.ink_soft)
            textSize = context.spPx(Style.BODY)
            textAlign = Paint.Align.CENTER
        }
        contentDescription = words
        canvas.drawText(words, width / 2f, height / 2f, paint)
    }

    // ---- Opening and closing

    fun open(path: ByteArray) {
        close()
        val mine = session
        val name = String(path, path.lastIndexOf(SLASH) + 1, path.size - path.lastIndexOf(SLASH) - 1,
            Charsets.UTF_8)
        kind = textKind(name) ?: TextKind.PROSE
        stats.opened()
        val shape = kind.shape
        TextThreads.read.execute {
            val opened = TextDocument.open(path, shape)
            val first = opened.document?.info()
            Work.main.post {
                if (mine != session) {
                    opened.document?.close()
                } else if (opened.document == null || first == null) {
                    onFailed(context.getString(if (opened.error == NativeText.NOT_TEXT)
                        R.string.text_not_text else R.string.text_cant_open))
                } else {
                    start(opened.document, first, mine)
                }
            }
        }
    }

    private fun start(opened: TextDocument, first: TextInfo, mine: Int) {
        document = opened
        store.open(opened)
        info = first
        place.start = if (first.table) 1 else 0
        place.count = first.rows
        digits = gutterDigits(first.lines)
        restyle()
        report(first)
        if (first.done) stats.logIndex(first.rows, first.length) else count(opened, mine)
    }

    private fun count(opened: TextDocument, mine: Int) {
        TextThreads.index.execute {
            var shownAt = 0L
            var done = false
            while (!done && !opened.isClosed) {
                done = opened.indexStep()
                val now = SystemClock.elapsedRealtime()
                if (!done && now - shownAt < COUNT_EVERY_MS) continue
                shownAt = now
                val next = opened.info()
                Work.main.post { if (mine == session) counted(next) }
            }
        }
    }

    private fun counted(next: TextInfo) {
        info = next
        place.count = next.rows
        val needed = gutterDigits(next.lines)
        if (needed != digits) {
            digits = needed
            if (kind.numbered && !next.table) restyle()
        }
        place.settle(viewport())
        request()
        invalidate()
        report(next)
        if (next.done) stats.logIndex(next.rows, next.length)
    }

    private fun report(now: TextInfo) {
        val number = if (now.table) now.rows else now.lines
        val counted = resources.getQuantityString(
            if (now.table) R.plurals.text_rows else R.plurals.text_lines,
            number.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            NumberFormat.getIntegerInstance().format(number))
        onInfo(context.getString(if (now.done) R.string.text_info else R.string.text_counting,
            counted, resources.getStringArray(R.array.text_encodings)[now.encoding]))
    }

    fun close() {
        session++
        selection.clear()
        thumb.hide()
        scroller.forceFinished(true)
        document?.close()
        document = null
        info = null
        store.open(null)
        place.reset()
        side = 0f
        columns = 0
        widest = 0f
        columnWidths.fill(0f)
        pinRow = NO_ROW
        atEnd = false
        seekTo = NO_ROW
        seeking = false
        invalidate()
    }

    // ---- Layout

    private fun restyle() {
        val now = info ?: return
        if (width == 0) return
        selection.clear()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = context.spPx(sizeSp)
            typeface = if (kind.mono) Typeface.MONOSPACE else Typeface.DEFAULT
            color = context.getColor(R.color.ink)
            density = resources.displayMetrics.density
        }
        val numberPaint = Paint(paint).apply {
            color = context.getColor(R.color.ink_soft)
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.RIGHT
        }
        val numbered = kind.numbered && !now.table
        val gutter = if (numbered) gutter(numberPaint) else 0
        store.restyle(TextStyleSpec(++generation, paint, numberPaint,
            maxOf(1, width - 2 * edge - gutter), wrap, numbered, now.table,
            context.dp(CELL_MOST), context.dp(CELL_PAD_X), context.dp(CELL_PAD_Y)))
        repin()
        request()
        invalidate()
    }

    private fun gutter(numberPaint: Paint) = ceil(numberPaint.measureText("0") * digits).toInt() + gutterGap

    private fun textLeft(): Int {
        val spec = store.spec ?: return edge
        return edge + if (spec.numbered) gutter(spec.numberPaint) else 0
    }

    private fun estimate(): Int {
        val spec = store.spec ?: return topPad
        return maxOf(1, spec.lineHeight + if (spec.table) 2 * spec.cellPadY else 0)
    }

    private fun heightOf(row: Long): Int {
        val height = store.get(row)?.height ?: estimate()
        return if (row == place.start && info?.table != true) height + topPad else height
    }

    private fun headerHeight() =
        if (info?.table == true) (store.header?.height ?: estimate()) + rule else 0

    private fun viewport() = maxOf(1, height - headerHeight())

    /** Rows that fill a screen. */
    private fun page() = (height / estimate() + 2).coerceAtMost(ROW_SLOTS / 4)

    private fun request() {
        val page = page()
        val first = maxOf(place.start, place.row - page)
        store.want(first, minOf(place.row + 3L * page, place.count).minus(first).toInt().coerceAtLeast(0))
    }

    private fun arrived(rows: List<PreparedRow>) {
        for (row in rows) {
            if (row.generation != generation) continue
            if (measuredFor != generation) {
                measuredFor = generation
                columnWidths.fill(0f)
                columns = 0
                widest = 0f
            }
            widest = maxOf(widest, row.width.toFloat())
            columns = maxOf(columns, row.widths.size)
            for (i in row.widths.indices) columnWidths[i] = maxOf(columnWidths[i], row.widths[i])
        }
        when {
            pinRow != NO_ROW -> repin()
            atEnd -> place.put(place.count - 1, PAST_END, viewport())
            else -> place.settle(viewport())
        }
        side = side.coerceIn(0f, maxSide())
        if (stats.takeFirstText()) onNextFrameCommitted(stats::logFirstText)
        invalidate()
        selection.moved()
        access.changed()
    }

    private fun maxSide(): Float {
        val spec = store.spec ?: return 0f
        if (spec.table) {
            var all = 0f
            for (i in 0 until columns) all += columnWidths[i]
            return maxOf(0f, all - (width - 2 * edge))
        }
        return if (spec.wrap) 0f else maxOf(0f, widest - spec.width)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        thumb.hide()
        if (w != oldw) {
            if (oldw != 0) pin(0f)
            restyle()
        } else {
            place.settle(viewport())
            request()
        }
    }

    // ---- Finding rows

    /** The row at height [y] of the view, or [NO_ROW]. Leaves its top in [rowTop]. */
    private fun rowAt(y: Float): Long {
        val header = headerHeight()
        if (y < header) {
            rowTop = 0f
            return if (store.header != null) 0 else NO_ROW
        }
        var top = header - place.offset
        var row = place.row
        while (row < place.count && top < height) {
            val tall = heightOf(row)
            if (y < top + tall) {
                rowTop = top
                return row
            }
            top += tall
            row++
        }
        return NO_ROW
    }

    private var rowTop = 0f

    private fun textTop(row: Long, top: Float) = if (row == place.start) top + topPad else top

    private fun pin(y: Float) {
        val at = maxOf(y, headerHeight().toFloat())
        val row = rowAt(at)
        if (row == NO_ROW) return
        atEnd = false
        pinRow = row
        pinY = at - headerHeight()
        pinShare = (at - rowTop) / heightOf(row)
    }

    private fun repin() {
        if (pinRow == NO_ROW) return
        place.put(pinRow, pinShare * heightOf(pinRow) - pinY, viewport())
    }

    override fun pointAt(x: Float, y: Float): TextPoint? {
        val index = rowAt(y)
        if (index == NO_ROW) return null
        val layout = store.get(index)?.layout ?: return null
        val line = layout.getLineForVertical((y - textTop(index, rowTop)).toInt())
        return TextPoint(index, layout.getOffsetForHorizontal(line, x - textLeft() + side))
    }

    override fun origin(row: Long, out: FloatArray): Boolean {
        var top = -place.offset
        var at = place.row
        while (at < place.count && top < height) {
            if (at == row) {
                out[0] = textLeft() - side
                out[1] = textTop(at, top)
                return true
            }
            top += heightOf(at)
            at++
        }
        return false
    }

    override fun prepared(row: Long): PreparedRow? = store.get(row)

    // ---- Drawing

    override fun onDraw(canvas: Canvas) {
        val read = info
        if (read != null && read.done && read.length == 0L) return drawEmpty(canvas)
        val spec = store.spec ?: return
        if (info == null) return
        if (spec.table) drawTable(canvas, spec) else drawLines(canvas, spec)
        selection.drawHandles(canvas)
        thumb.draw(canvas)
    }

    private fun drawLines(canvas: Canvas, spec: TextStyleSpec) {
        val left = textLeft()
        var top = -place.offset
        var index = place.row
        while (index < place.count && top < height) {
            val row = store.get(index)
            val layout = row?.layout
            if (row != null && layout != null) {
                val y = textTop(index, top)
                val number = row.number
                if (number != null && spec.numbered) {
                    canvas.drawText(number, (left - gutterGap).toFloat(), y + layout.getLineBaseline(0),
                        spec.numberPaint)
                }
                val saved = canvas.save()
                // Sideways scrolled text stays clear of the numbers.
                if (!spec.wrap) canvas.clipRect(if (spec.numbered) left else 0, 0, width, height)
                canvas.translate(left - side, y)
                selection.drawBehind(canvas, row)
                layout.draw(canvas)
                canvas.restoreToCount(saved)
            }
            top += heightOf(index)
            index++
        }
    }

    private fun drawTable(canvas: Canvas, spec: TextStyleSpec) {
        val header = headerHeight()
        val saved = canvas.save()
        canvas.clipRect(0, header, width, height)
        var top = header - place.offset
        var index = place.row
        while (index < place.count && top < height) {
            store.get(index)?.let { drawCells(canvas, spec, it, top) }
            top += heightOf(index)
            index++
        }
        canvas.restoreToCount(saved)
        store.header?.let { drawCells(canvas, spec, it, 0f) }
        canvas.drawRect(0f, (header - rule).toFloat(), width.toFloat(), header.toFloat(), rulePaint)
    }

    private fun drawCells(canvas: Canvas, spec: TextStyleSpec, row: PreparedRow, top: Float) {
        var x = edge - side
        for (i in row.shown.indices) {
            if (x >= width) break
            val wide = columnWidths[i]
            if (x + wide > 0) {
                canvas.drawText(row.shown[i], x + spec.cellPadX, top + row.baseline, spec.paint)
            }
            x += wide
        }
    }

    // ---- Scrolling

    private fun scrollDown(dy: Float): Boolean {
        pinRow = NO_ROW
        atEnd = false
        val moved = place.scrollBy(dy, viewport())
        if (moved) {
            request()
            showThumb()
            selection.moved()
            invalidate()
        }
        return moved
    }

    private fun scrollSide(dx: Float) {
        side = (side + dx).coerceIn(0f, maxSide())
        selection.moved()
        invalidate()
    }

    private fun showThumb() {
        val now = info ?: return
        val rows = place.count - place.start
        val page = page()
        if (rows <= page.toLong() * THUMB_SCREENS) return thumb.hide()
        thumb.show(if (now.done) thumbAt(place.row - place.start, rows, page)
            else thumbAtOffset(store.get(place.row)?.row?.offset ?: 0, now.length))
    }

    private fun jump(row: Long) {
        pinRow = NO_ROW
        atEnd = row >= place.count - 1
        place.put(row, if (atEnd) PAST_END else 0f, viewport())
        request()
        invalidate()
    }

    private fun thumbDragged(at: Float) {
        val now = info ?: return
        if (now.done) return jump(place.start + rowFor(at, place.count - place.start, page()))
        // Lines are still being counted: by position in the file, as far as it is counted.
        seekTo = offsetFor(at, now.length)
        if (!seeking) seek()
    }

    private fun seek() {
        val opened = document ?: return
        val offset = seekTo
        if (offset == NO_ROW) return
        seekTo = NO_ROW
        seeking = true
        val mine = session
        TextThreads.read.execute {
            if (opened.isClosed) return@execute
            val row = opened.rowAt(offset)
            Work.main.post {
                if (mine != session) return@post
                seeking = false
                jump(row)
                seek()
            }
        }
    }

    override fun computeScroll() {
        if (flingAxis == AXIS_NONE) return
        if (scroller.computeScrollOffset()) {
            if (flingAxis == AXIS_SIDE) {
                scrollSide(scroller.currX - side)
            } else {
                val dy = scroller.currY - flingY
                flingY = scroller.currY
                if (dy != 0 && !scrollDown(dy.toFloat())) scroller.forceFinished(true)
            }
            stats.frame(drawingTime, 1000f / (display?.refreshRate ?: DEFAULT_HZ))
            postInvalidateOnAnimation()
        } else {
            flingAxis = AXIS_NONE
            stats.flingEnded()
        }
    }

    // ---- Touch

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (pinched) return false
            if (axis == AXIS_NONE) {
                axis = if (abs(dx) > abs(dy) && maxSide() > 0) AXIS_SIDE else AXIS_DOWN
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            if (axis == AXIS_SIDE) scrollSide(dx) else scrollDown(dy)
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (pinched || axis == AXIS_NONE) return false
            flingAxis = axis
            flingY = 0
            if (axis == AXIS_SIDE) {
                scroller.fling(side.toInt(), 0, -vx.toInt(), 0, 0, maxSide().toInt(), 0, 0)
            } else {
                scroller.fling(0, 0, 0, -vy.toInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
            }
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (selection.active) selection.clear() else onTap()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!pinched) longPressed(e.x, e.y)
        }
    })

    private val pinch = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var from = 0f
            private var scale = 1f

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinched = true
                from = sizeSp
                scale = 1f
                parent?.requestDisallowInterceptTouchEvent(true)
                pin(detector.focusY)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scale *= detector.scaleFactor
                val next = textSizeFor(from, scale)
                if (next != sizeSp) {
                    sizeSp = next
                    restyle()
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) = Prefs.setTextSize(context, sizeSp)
        }).apply { isQuickScaleEnabled = false }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true)
            flingAxis = AXIS_NONE
            stats.flingEnded()
            axis = AXIS_NONE
            pinched = false
            if (thumb.grab(event.x, event.y) || selection.grab(event.x, event.y)) {
                pinRow = NO_ROW
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        val ended = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (thumb.held) {
            if (action == MotionEvent.ACTION_MOVE) thumbDragged(thumb.drag(event.y))
            if (ended) thumb.release()
            return true
        }
        if (selection.dragging) {
            if (action == MotionEvent.ACTION_MOVE) {
                // Near an edge the text moves along.
                if (event.y < context.dp(Space.TOUCH)) scrollDown(-estimate().toFloat())
                else if (event.y > height - context.dp(Space.TOUCH)) scrollDown(estimate().toFloat())
                selection.drag(event.x, event.y)
            }
            if (ended) selection.release()
            return true
        }
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }

    private fun longPressed(x: Float, y: Float) {
        if (info?.table == true) {
            val cell = cellAt(x, y) ?: return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            clip(cell)
        } else if (selection.selectWord(x, y)) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private fun cellAt(x: Float, y: Float): String? {
        val index = rowAt(y)
        if (index == NO_ROW) return null
        val row = (if (y < headerHeight()) store.header else store.get(index)) ?: return null
        var right = edge - side
        for (i in row.row.cells.indices) {
            right += columnWidths[i]
            if (x < right) return row.row.cells[i]
        }
        return null
    }

    // ---- Copy

    override fun copy(start: TextPoint, end: TextPoint) {
        val opened = document ?: return
        val wanted = end.row - start.row + 1
        TextThreads.read.execute {
            if (opened.isClosed) return@execute
            val rows = opened.rows(start.row, wanted.coerceAtMost(MAX_ROWS_PER_READ.toLong()).toInt())
            val to = if (rows.size.toLong() == wanted) end.char else Int.MAX_VALUE
            val text = joinRows(rows, start.char, to, MAX_COPY_CHARS)
            Work.main.post { clip(text) }
        }
    }

    private fun clip(text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(context.getString(R.string.text_copy), text))
        // Android 13 and later say so themselves.
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, R.string.text_copied, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Screen reader

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = access

    override fun dispatchHoverEvent(event: MotionEvent) = access.hover(event) || super.dispatchHoverEvent(event)

    override fun visibleRows(action: (slot: Int, bounds: Rect) -> Unit) {
        val header = headerHeight()
        if (info?.table == true && store.header != null) {
            bounds.set(0, 0, width, header)
            action(ROW_SLOTS, bounds)
        }
        var top = header - place.offset
        var index = place.row
        while (index < place.count && top < height) {
            val tall = heightOf(index)
            if (store.get(index) != null) {
                bounds.set(0, maxOf(header, top.toInt()), width, minOf(height, (top + tall).toInt()))
                if (!bounds.isEmpty) action((index % ROW_SLOTS).toInt(), bounds)
            }
            top += tall
            index++
        }
    }

    override fun rowIn(slot: Int): PreparedRow? = if (slot == ROW_SLOTS) store.header else store.slot(slot)

    override fun rowSlotAt(x: Float, y: Float): Int {
        val index = rowAt(y)
        return when {
            index == NO_ROW -> -1
            y < headerHeight() -> ROW_SLOTS
            store.get(index) == null -> -1
            else -> (index % ROW_SLOTS).toInt()
        }
    }

    override fun page(forward: Boolean): Boolean {
        val step = viewport() * PAGE_SHARE
        return scrollDown(if (forward) step else -step).also { if (it) access.changed() }
    }

    override fun tapped() = onTap()

    override fun copyRow(row: PreparedRow) = clip(row.text)

    override fun onDetachedFromWindow() {
        selection.clear()
        thumb.hide()
        scroller.forceFinished(true)
        super.onDetachedFromWindow()
    }
}
