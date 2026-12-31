package app.blitzfiles.view.pdf

import app.blitzfiles.design.style
import app.blitzfiles.design.TextStyle
import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.core.Perf
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp

/** Screens a document must be longer than before it gets a handle. */
private const val HANDLE_SCREENS = 2
private const val LINGER_MS = 1500L

/**
 * A PDF, its pages one under another, on a dark ground. Set the callbacks, then [open]; call
 * [close] when done (leaving the window also closes). Failures are reported to [onFailed] with
 * words to show; the view itself only asks for passwords. The file is drawn by [PdfService].
 */
class PdfView(context: Context) : FrameLayout(context), ComponentCallbacks2 {
    var onTap: () -> Unit = {}
    /** The page most on screen, from 1, and how many there are. */
    var onInfo: (page: Int, pages: Int) -> Unit = { _, _ -> }
    var onFailed: (reason: String) -> Unit = {}

    private val layout = PageLayout(context.dp(Space.SMALL))
    private val view = Viewport(layout)
    private val store = PageStore()
    private val planner = RenderPlanner(layout, view, store)
    private val stats = PdfStats()
    private val gestures = PdfGestures(this, view, ::moved, ::rested) { onTap() }
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)

    private var document: PdfDocument? = null
    /** The caller's: never recycled here. */
    private var preview: Bitmap? = null
    private var pages = 0
    /** Where to begin, from 0, once the pages are known. */
    private var start = 0
    private var page = 0
    private var busy = false
    private var forward = true
    private var lastY = 0.0

    private val paper = Paint().apply { color = context.getColor(R.color.pdf_paper) }
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val spot = RectF()

    private val handle = PageHandle(context, ::track, ::jump, ::rested)
    private val bubble = TextView(context).apply {
        style(TextStyle.ENTRY, R.color.pdf_on_bubble)
        background = Slant(context.getColor(R.color.pdf_bubble), 0f,
            context.dp(Style.BUBBLE_CUT).toFloat())
        gravity = Gravity.CENTER
        minWidth = context.dp(Space.TOUCH)
        minHeight = context.dp(Space.TOUCH)
        setPadding(context.dp(Space.EDGE), context.dp(Space.SMALL),
            context.dp(Space.EDGE), context.dp(Space.SMALL))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private var password: PasswordPanel? = null
    private val hideHandle = Runnable {
        if (!handle.dragging) handle.visibility = View.INVISIBLE
    }

    init {
        setBackgroundColor(context.getColor(R.color.pdf_ground))
        setWillNotDraw(false)
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        val touch = context.dp(Space.TOUCH)
        addView(bubble, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.RIGHT).apply { rightMargin = touch })
        handle.visibility = View.INVISIBLE
        addView(handle, LayoutParams(touch, touch, Gravity.TOP or Gravity.RIGHT))
    }

    /**
     * Shows the file at [path]. [preview], from [PdfPreviews] and so shaped like the first page,
     * is on screen as page 1 until that page is sharp.
     */
    fun open(path: ByteArray, preview: Bitmap?, at: Int = 0) {
        close()
        start = at
        this.preview = preview
        stats.opened()
        // Until the count is known there is one page, the preview's.
        layout.reset(1, preview?.let { it.height.toFloat() / it.width } ?: PageLayout.A4)
        view.reset()
        lastY = 0.0
        val opening = PdfDocument(context, path, ::failed)
        document = opening
        unlock(opening, null)
        invalidate()
    }

    /** A picture of page 1 that came after [open]: shown until that page is sharp. */
    fun preview(picture: Bitmap) {
        if (document == null || password?.visibility == View.VISIBLE || store.bases.get(0) != null) return
        preview = picture
        if (pages == 0) layout.reset(1, picture.height.toFloat() / picture.width)
        invalidate()
    }

    /** Frees everything and ends the drawing process. */
    fun close() {
        stats.closed()
        gestures.stop()
        document?.close()
        document = null
        store.reset(0)
        layout.reset(0)
        preview = null
        pages = 0
        page = 0
        busy = false
        password?.dismiss()
        removeCallbacks(hideHandle)
        handle.visibility = View.INVISIBLE
        bubble.visibility = View.GONE
        contentDescription = null
        invalidate()
    }

    private fun unlock(opening: PdfDocument, typed: String?) {
        busy = true
        opening.open(typed) { count ->
            busy = false
            when {
                count == null -> askPassword(opening, typed != null)
                count == 0 -> refuse(R.string.pdf_empty)
                else -> opened(count)
            }
        }
    }

    private fun askPassword(opening: PdfDocument, again: Boolean) {
        if (Build.VERSION.SDK_INT < 35) return refuse(R.string.pdf_protected)
        val panel = password ?: PasswordPanel(context) { typed ->
            document?.let { unlock(it, typed) }
        }.also {
            password = it
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        // The preview would show behind the question.
        preview = null
        layout.reset(0)
        invalidate()
        if (opening === document) panel.ask(again)
    }

    private fun opened(count: Int) {
        pages = count
        store.reset(count)
        layout.reset(count, preview?.let { it.height.toFloat() / it.width } ?: PageLayout.A4)
        val at = start.coerceIn(0, count - 1)
        start = 0
        view.moveTo(view.x, if (at > 0) layout.top(at).toDouble() else view.y)
        report()
        pump()
        invalidate()
    }

    private fun failed(why: PdfFailure) = refuse(when (why) {
        PdfFailure.UNREADABLE -> R.string.pdf_unreadable
        PdfFailure.DIED -> R.string.pdf_cant_show
        PdfFailure.DAMAGED -> R.string.pdf_damaged
        PdfFailure.NEEDS_PASSWORD -> R.string.pdf_protected
        PdfFailure.UNSUPPORTED -> R.string.pdf_unsupported
    })

    private fun refuse(words: Int) {
        close()
        onFailed(context.getString(words))
    }

    /** Asks for the next thing, one at a time. */
    private fun pump() {
        val from = document ?: return
        if (busy || pages == 0 || windowVisibility != View.VISIBLE) return
        val job = planner.next(forward, gestures.still && !handle.dragging) ?: return
        busy = true
        val started = Perf.now()
        // A tile placed for another width would be in the wrong place.
        val width = layout.width
        when (job) {
            is PdfJob.Sizes -> from.sizes(job.from, job.count) { sizes ->
                busy = false
                measured(job, sizes)
                pump()
            }
            is PdfJob.Base -> from.render(job.spec) { bitmap ->
                busy = false
                val at = job.spec.page
                if (bitmap == null) store.broken.add(at) else {
                    stats.rendered(started, store.bytes + bitmap.allocationByteCount)
                    store.putBase(at, bitmap)
                    if (at == 0) stats.firstSharp()
                }
                invalidate()
                pump()
            }
            is PdfJob.Tile -> from.render(job.spec) { bitmap ->
                busy = false
                if (bitmap == null) store.broken.add(job.spec.page)
                else if (width != layout.width) bitmap.recycle()
                else {
                    stats.rendered(started, store.bytes + bitmap.allocationByteCount)
                    store.putTile(job.spec.page, PageTile(bitmap, job.area, job.zoom))
                }
                invalidate()
                pump()
            }
        }
    }

    /** Real sizes replace estimates without moving what is in the middle of the screen. */
    private fun measured(job: PdfJob.Sizes, sizes: IntArray?) {
        val half = view.height / 2.0 / view.zoom
        val middle = layout.keeping(view.y + half) {
            for (i in 0 until job.count) {
                val at = job.from + i
                val width = sizes?.getOrNull(i * 2) ?: 0
                val height = sizes?.getOrNull(i * 2 + 1) ?: 0
                if (width > 0 && height > 0) {
                    store.points[at] = width
                    layout.set(at, height.toFloat() / width)
                } else {
                    // Known, so that it isn't asked for again, and blank.
                    layout.set(at, layout.shape(at))
                    store.broken.add(at)
                }
            }
            layout.rebuild()
        }
        // At the very top, stay there.
        view.moveTo(view.x, if (view.y <= 0.0) 0.0 else middle - half)
        lastY = view.y
        invalidate()
    }

    private fun moved() {
        if (view.y != lastY) forward = view.y > lastY
        lastY = view.y
        stats.moving(display?.refreshRate ?: 60f)
        showHandle()
        report()
        pump()
        invalidate()
    }

    private fun rested() {
        bubble.visibility = View.GONE
        if (!gestures.still) return
        stats.still()
        removeCallbacks(hideHandle)
        if (!accessibility.isEnabled) postDelayed(hideHandle, LINGER_MS)
        pump()
    }

    private fun track() = maxOf(1, height - context.dp(Space.TOUCH)).toFloat()

    private fun showHandle() {
        val long = view.height > 0 && view.maxY > view.height.toDouble() * (HANDLE_SCREENS - 1)
        if (!long) {
            handle.visibility = View.INVISIBLE
            return
        }
        removeCallbacks(hideHandle)
        handle.visibility = View.VISIBLE
        if (!handle.dragging) handle.translationY = track() * (view.y / view.maxY).toFloat()
    }

    private fun jump(at: Float) {
        gestures.stop()
        view.moveTo(view.x, view.maxY * at)
        moved()
        bubble.text = String.format("%d", page)
        bubble.translationY = handle.translationY
        bubble.visibility = View.VISIBLE
    }

    /** Tells the host and the screen reader which page is most on screen. */
    private fun report() {
        if (pages == 0 || view.height == 0) return
        var best = layout.pageAt(view.y)
        var most = 0.0
        var at = best
        while (at < pages && layout.top(at) < view.bottom) {
            val shown = minOf(view.bottom, layout.top(at) + layout.pageHeight(at)) -
                maxOf(view.y, layout.top(at))
            if (shown > most) {
                most = shown
                best = at
            }
            at++
        }
        if (page == best + 1) return
        page = best + 1
        contentDescription = context.getString(R.string.pdf_page_of, page, pages)
        onInfo(page, pages)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val half = view.height / 2.0 / view.zoom
        val middle = layout.keeping(view.y + half) { layout.setWidth(w) }
        val top = view.y
        view.width = w
        view.height = h
        store.setView(w, h)
        // Everything was drawn for the old width.
        if (w != oldw) store.clear()
        val scaled = if (top <= 0.0) 0.0 else middle - h / 2.0 / view.zoom
        view.moveTo(if (oldw > 0) view.x * w / oldw else 0.0, scaled)
        lastY = view.y
        // Not during layout, where a changed description would ask for another pass.
        post {
            report()
            pump()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (layout.count == 0 || view.width == 0) return
        val zoom = view.zoom
        val left = (-view.x * zoom).toFloat()
        val right = left + layout.width * zoom
        var at = layout.pageAt(view.y)
        while (at < layout.count && layout.top(at) < view.bottom) {
            val top = ((layout.top(at) - view.y) * zoom).toFloat()
            spot.set(left, top, right, top + (layout.pageHeight(at) * zoom).toFloat())
            canvas.drawRect(spot, paper)
            val base = store.bases.get(at) ?: if (at == 0) preview else null
            if (base != null) canvas.drawBitmap(base, null, spot, picture)
            else if (at !in store.broken) stats.pageNotReady()
            val tile = store.tiles.get(at)
            if (tile != null) {
                spot.set(left + tile.area.left * zoom, top + tile.area.top * zoom,
                    left + tile.area.right * zoom, top + tile.area.bottom * zoom)
                canvas.drawBitmap(tile.bitmap, null, spot, picture)
            }
            at++
        }
    }

    override fun computeScroll() = gestures.computeScroll()

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (document == null || password?.visibility == View.VISIBLE) return false
        gestures.touch(event)
        return true
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.ScrollView"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = pages > 0
        if (view.y < view.maxY) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
        if (view.y > 0) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    /** A screen at a time. */
    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val step = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
            else -> return super.performAccessibilityAction(action, arguments)
        }
        gestures.stop()
        view.moveTo(view.x, view.y + step * view.height / view.zoom)
        moved()
        rested()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.registerComponentCallbacks(this)
    }

    override fun onDetachedFromWindow() {
        context.unregisterComponentCallbacks(this)
        close()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) post { pump() }
    }

    /** Hidden, everything is freed; merely short of memory, what is on screen stays. */
    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) store.clear()
        else if (pages > 0 && view.height > 0) {
            val first = layout.pageAt(view.y)
            val last = layout.pageAt(view.bottom - 1)
            store.keep(IntArray(last - first + 1) { first + it }, first, last)
        }
        invalidate()
    }

    override fun onConfigurationChanged(newConfig: Configuration) =
        super<FrameLayout>.onConfigurationChanged(newConfig)

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() = onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
}
