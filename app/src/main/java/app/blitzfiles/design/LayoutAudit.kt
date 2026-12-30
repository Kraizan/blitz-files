package app.blitzfiles.design

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.browse.ScreenHeader
import app.blitzfiles.home.HEADING
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Words nearer than this to the edge of their shape are reported, dp. */
private const val NEAR_EDGE = 8
/** How long after the last layout the audit runs, ms. */
private const val SETTLE_MS = 400L

private const val TAG = "LayoutAudit"
/** The tag of a test build's label. */
private const val TEST_BAR = "testbar"
/** Shapes less high than this mark text, as a highlight does; they don't hold it. */
private const val MARK_HEIGHT = 24

private fun inside(outline: List<FloatArray>, x: Float, y: Float): Boolean {
    var within = false
    for (points in outline) {
        var j = points.size - 2
        for (i in points.indices step 2) {
            if ((points[i + 1] > y) != (points[j + 1] > y) && x < (points[j] - points[i]) *
                (y - points[i + 1]) / (points[j + 1] - points[i + 1]) + points[i]) {
                within = !within
            }
            j = i
        }
    }
    return within
}

/**
 * In a test build only: after every layout, says what is wrong with it, as `LayoutAudit` lines.
 * A line names the screen, the view and numbers in dp, never any text: that may be a file name.
 */
class LayoutAudit private constructor(
    private val activity: Activity, private val screen: () -> String,
) {
    private val found = LinkedHashSet<String>()
    private var last = emptySet<String>()
    private val density get() = activity.resources.displayMetrics.density

    private fun dp(pixels: Float) = (pixels / density).roundToInt()

    private fun name(view: View): String {
        val id = if (view.id == View.NO_ID || view.id ushr 24 == 0) ""
            else runCatching { "#" + view.resources.getResourceEntryName(view.id) }.getOrDefault("")
        val kind = view.javaClass.simpleName.ifEmpty { view.javaClass.superclass?.simpleName ?: "View" }
        return kind + id
    }

    private fun say(view: View, what: String) {
        found.add("view=${name(view)} $what")
    }

    private fun bounds(view: View): RectF {
        val at = IntArray(2)
        view.getLocationInWindow(at)
        return RectF(at[0].toFloat(), at[1].toFloat(),
            at[0] + view.width.toFloat(), at[1] + view.height.toFloat())
    }

    private fun shows(view: View) =
        view.visibility == View.VISIBLE && view.alpha > 0f && view.width > 0 && view.height > 0

    private fun run(window: View) {
        found.clear()
        val frame = bounds(window)
        if (frame.width() < 1) return
        walk(window, frame)
        drawn(window)
        if (found == last) return
        last = LinkedHashSet(found)
        val where = screen()
        Log.d(TAG, "screen=$where window=${dp(frame.width())}x${dp(frame.height())} " +
            "text=${activity.resources.configuration.fontScale} issues=${found.size}")
        found.forEach { Log.d(TAG, "screen=$where $it") }
    }

    private fun scrolls(view: View) =
        view is ScrollView || view is HorizontalScrollView || view is RecyclerView

    /** The test build's own label, and what a page or a veil has put out of reach. */
    private fun ignored(view: View) = view.tag == TEST_BAR ||
        view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

    /** Whether [box] is partly or wholly scrolled out of something that holds [view]. */
    private fun scrolledOut(view: View, box: RectF): Boolean {
        var at = view.parent
        while (at is View) {
            if (scrolls(at)) {
                val holder = bounds(at)
                holder.inset(-1f, -1f)
                if (!holder.contains(box)) return true
            }
            at = at.parent
        }
        return false
    }

    private fun walk(view: View, frame: RectF) {
        if (!shows(view) || ignored(view)) return
        // An item scrolled partly out is none of the layout's doing.
        val parent = view.parent
        if (parent is View && !scrolls(parent) && view !is ViewGroup &&
            scrolledOut(view, bounds(view))) return
        if (parent is RecyclerView && scrolledOut(view, bounds(view))) return
        if (view.isClickable && view.isEnabled && view !is ViewGroup) target(view)
        else if (view.isClickable && view.isEnabled && view.hasOnClickListeners() &&
            view.contentDescription != null) target(view)
        if (view is TextView) text(view, frame)
        if (view.tag == HEADING) heading(view as TextView)
        if (view is ScreenHeader) titleLine(view)
        if (view.tag == STICKY) aboveButtons(view)
        if (view !is ViewGroup) return
        val children = (0 until view.childCount).map(view::getChildAt).filter(::shows)
        for (child in children) {
            // What scrolls may be longer than what holds it, one way.
            val sideways = view !is HorizontalScrollView
            val downwards = view !is ScrollView && view !is RecyclerView
            // What may run past its parent says so; home keeps its height under a keyboard.
            if (!view.clipChildren || child.id == R.id.home || ignored(child)) continue
            // So does the dimming over it while searching.
            if (child.javaClass == View::class.java &&
                children.any { it.id == R.id.home && it.height == child.height }) continue
            val over = maxOf(
                if (sideways) maxOf(-child.x, child.x + child.width - view.width) else 0f,
                if (downwards) maxOf(-child.y, child.y + child.height - view.height) else 0f)
            if (over > 1) say(child, "outside its parent ${name(view)} by ${dp(over)}dp")
        }
        // In a FrameLayout one thing is meant to lie over another.
        // The header's line reaches up beside its title on purpose.
        if (view is LinearLayout && view !is ScreenHeader || view.javaClass.simpleName == "Body") {
            for (i in children.indices) for (j in i + 1 until children.size) {
                // Home's "See all" reaches over the gaps on purpose.
                if (reaches(children[i]) || reaches(children[j])) continue
                val a = bounds(children[i])
                val b = bounds(children[j])
                val wide = minOf(a.right, b.right) - maxOf(a.left, b.left)
                val tall = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
                if (wide > 1 && tall > 1) {
                    say(children[i], "overlaps ${name(children[j])} by ${dp(wide)}x${dp(tall)}dp")
                }
            }
        }
        children.forEach { walk(it, frame) }
    }

    private fun reaches(view: View) = view is Button && view.translationZ > 0

    /** Where the words of [view] are seen, in the window: their top, baseline and bottom. */
    private fun ink(view: TextView, word: String = view.text.toString()): Triple<Float, Float, Float> {
        val ink = Rect()
        view.paint.getTextBounds(word, 0, word.length, ink)
        val baseline = bounds(view).top + view.baseline
        return Triple(baseline + ink.top, baseline, baseline + ink.bottom)
    }

    /** Reports a gap more than 1dp from [wanted]; with [mayShrink], only one that is more. */
    private fun gap(view: View, what: String, pixels: Float, wanted: Int, mayShrink: Boolean = false) {
        val off = pixels / density - wanted
        if (off > 1 || off < -1 && !mayShrink) say(view, "$what ${dp(pixels)}dp, not ${wanted}dp")
    }

    /** A heading on home: the gaps between its ink and what is seen over and under it. */
    private fun heading(view: TextView) {
        val body = view.parent as ViewGroup
        val (top, _, bottom) = ink(view)
        val others = (0 until body.childCount).map(body::getChildAt)
            .filter { it !== view && shows(it) && !reaches(it) }.map(::bounds)
        // Short windows give the gaps up, both headings alike.
        val short = activity.resources.configuration.screenHeightDp < 780
        others.filter { it.bottom <= top }.maxOfOrNull { it.bottom }?.let {
            gap(view, "over the heading", top - it, Space.SECTION, short)
        }
        others.filter { it.top >= bottom - density }.minOfOrNull { it.top }?.let {
            gap(view, "under the heading", it - bottom, Space.HEAD, short)
        }
    }

    private fun titleLine(header: ScreenHeader) {
        if (!shows(header.line) ||
            activity.resources.configuration.screenHeightDp < Space.SHORT ||
            activity.resources.configuration.fontScale > 1.3f) return
        val title = bounds(header.title).top + header.title.baseline
        val baseline = bounds(header.line).top + header.line.baseline
        val capitals = Rect().also { header.line.paint.getTextBounds("H", 0, 1, it) }.height()
        gap(header.line, "title to line", baseline - capitals - title, Space.TITLE_LINE)
        val strip = header.under.getChildAt(0)
        if (strip != null && shows(strip)) {
            gap(strip, "line to what follows", bounds(strip).top - baseline, Space.EDGE)
        }
    }

    private fun aboveButtons(buttons: View) {
        val column = buttons.parent as ViewGroup
        val before = column.getChildAt(column.indexOfChild(buttons) - 1) as? TextView ?: return
        if (before.layout == null) return
        val under = bounds(before).top +
            before.layout.getLineBaseline(before.lineCount - 1) + before.paint.descender()
        gap(buttons, "over the buttons", bounds(buttons).top - under,
            if (before.isAccessibilityHeading) Space.HEAD else Frame.TEXT_TO_BUTTONS)
    }

    private fun target(view: View) {
        val least = Space.TOUCH * density - 1
        if (view.width < least || view.height < least) {
            say(view, "touch target ${dp(view.width.toFloat())}x${dp(view.height.toFloat())}dp")
        }
    }

    private fun text(view: TextView, frame: RectF) {
        val layout = view.layout ?: return
        val text = layout.text
        if (text.isEmpty()) return
        val box = bounds(view)
        for (line in 0 until layout.lineCount) {
            val end = layout.getLineEnd(line)
            if (layout.getEllipsisCount(line) > 0) {
                say(view, "shortened: ${layout.getEllipsisCount(line)} of ${text.length} chars " +
                    "cut, ${dp(box.width())}dp wide")
            } else if (line < layout.lineCount - 1 && end in 1 until text.length &&
                Character.isLetterOrDigit(text[end - 1]) && Character.isLetterOrDigit(text[end])) {
                say(view, "wraps inside a word at char $end of ${text.length}, " +
                    "${dp(box.width())}dp wide")
            }
        }
        val need = layout.height + view.compoundPaddingTop + view.compoundPaddingBottom
        if (view !is android.widget.EditText && need > view.height + 1) {
            say(view, "cut off: needs ${dp(need.toFloat())}dp of height, " +
                "has ${dp(view.height.toFloat())}dp")
        }
        // The shared grid: what starts or ends near a side does so at one of the two edges.
        val left = box.left - frame.left + view.totalPaddingLeft + layout.getLineLeft(0)
        val right = frame.right - (box.left + view.totalPaddingLeft + layout.getLineRight(0))
        for ((side, gap) in listOf("left" to left, "right" to right)) {
            // A button's words are centred in its shape, not set on the grid.
            if (view is Button || view.parent?.parent is HorizontalScrollView) break
            val at = dp(gap - Space.side(dp(frame.width())) * density)
            if (at in 0..28 && at != Space.EDGE && at != Frame.SIDE) {
                say(view, "$side edge of text at ${at}dp, off the grid")
            }
        }
    }

    /** One piece of drawn text, or one filled shape, where it is in the window. */
    private class Mark(
        val box: RectF, val outline: List<FloatArray>?, val order: Int, val over: Float = 0f,
    )

    /** A canvas that notes where text and shapes go, and draws no pictures. */
    private class Recorder(bitmap: Bitmap) : Canvas(bitmap) {
        val texts = ArrayList<Mark>()
        val shapes = ArrayList<Mark>()
        private val matrix = Matrix()
        private var order = 0

        @Suppress("DEPRECATION")
        private fun mapped(box: RectF): RectF {
            getMatrix(matrix)
            return RectF(box).also(matrix::mapRect)
        }

        private fun note(text: String, x: Float, y: Float, paint: Paint) {
            if (text.isBlank() || paint.alpha == 0) return
            val ink = Rect()
            paint.getTextBounds(text, 0, text.length, ink)
            val width = paint.measureText(text)
            val start = when (paint.textAlign) {
                Paint.Align.CENTER -> x - width / 2
                Paint.Align.RIGHT -> x - width
                else -> x
            }
            val box = RectF(start + ink.left, y + ink.top, start + ink.right, y + ink.bottom)
            if (box.isEmpty) return
            val clip = Rect()
            if (!getClipBounds(clip)) return
            // Scrolled partly or wholly out of what clips it, so not on the screen as drawn.
            if (box.top < clip.top - 1 || box.bottom > clip.bottom + 1) return
            val over = maxOf(clip.left - box.left, box.right - clip.right)
            texts.add(Mark(mapped(box), null, order++, maxOf(0f, over)))
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) =
            note(text, x, y, paint)

        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) =
            note(text.substring(start, end), x, y, paint)

        override fun drawText(
            text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint,
        ) = note(text.substring(start, end), x, y, paint)

        override fun drawText(
            text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint,
        ) = note(String(text, index, count), x, y, paint)

        override fun drawTextRun(
            text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int,
            x: Float, y: Float, isRtl: Boolean, paint: Paint,
        ) = note(text.substring(start, end), x, y, paint)

        override fun drawTextRun(
            text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int,
            x: Float, y: Float, isRtl: Boolean, paint: Paint,
        ) = note(String(text, index, count), x, y, paint)

        private fun shape(path: Path, paint: Paint) {
            if (paint.style == Paint.Style.STROKE || paint.alpha == 0) return
            @Suppress("DEPRECATION")
            getMatrix(matrix)
            val moved = Path(path).apply { transform(matrix) }
            val measure = PathMeasure(moved, true)
            val outline = ArrayList<FloatArray>()
            val point = FloatArray(2)
            do {
                val length = measure.length
                if (length <= 0) continue
                val steps = (length / 4).toInt().coerceIn(4, 1024)
                outline.add(FloatArray(steps * 2).also { points ->
                    for (i in 0 until steps) {
                        measure.getPosTan(length * i / steps, point, null)
                        points[i * 2] = point[0]
                        points[i * 2 + 1] = point[1]
                    }
                })
            } while (measure.nextContour())
            val box = RectF()
            moved.computeBounds(box, true)
            // What an opaque shape is drawn over can't be seen.
            if (paint.alpha == 255) {
                texts.removeAll { inside(outline, it.box.centerX(), it.box.centerY()) }
                shapes.removeAll {
                    box.contains(it.box) && inside(outline, it.box.centerX(), it.box.centerY())
                }
            }
            shapes.add(Mark(box, outline, order++))
        }

        /** An opaque fill, as under a viewer's photo, hides what was drawn before it. */
        override fun drawColor(color: Int) {
            val clip = Rect()
            if (Color.alpha(color) != 255 || !getClipBounds(clip)) return
            val box = mapped(RectF(clip))
            texts.removeAll { box.contains(it.box.centerX(), it.box.centerY()) }
            shapes.removeAll { box.contains(it.box) }
        }

        private fun rect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) =
            shape(Path().apply { addRect(left, top, right, bottom, Path.Direction.CW) }, paint)

        override fun drawPath(path: Path, paint: Paint) = shape(path, paint)
        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) =
            rect(left, top, right, bottom, paint)
        override fun drawRect(box: RectF, paint: Paint) =
            rect(box.left, box.top, box.right, box.bottom, paint)
        override fun drawRect(box: Rect, paint: Paint) = rect(box.left.toFloat(), box.top.toFloat(),
            box.right.toFloat(), box.bottom.toFloat(), paint)
        override fun drawRoundRect(box: RectF, rx: Float, ry: Float, paint: Paint) =
            shape(Path().apply { addRoundRect(box, rx, ry, Path.Direction.CW) }, paint)

        // Pictures may be ones only the screen can draw.
        override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {}
        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: Rect, paint: Paint?) {}
        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {}
        override fun drawBitmap(bitmap: Bitmap, matrix: Matrix, paint: Paint?) {}
    }

    /** The deepest view under a point, to name what drew there. */
    private fun under(view: View, x: Float, y: Float): View {
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                // A plain view is a veil or a spacer: it draws no words.
                if (child.javaClass != View::class.java && shows(child) &&
                    bounds(child).contains(x, y)) return under(child, x, y)
            }
        }
        return view
    }

    private fun distance(outline: List<FloatArray>, x: Float, y: Float): Float {
        var least = Float.MAX_VALUE
        for (points in outline) {
            for (i in points.indices step 2) {
                least = minOf(least, hypot(points[i] - x, points[i + 1] - y))
            }
        }
        return least
    }

    /** Whether [shape] is something that [text], drawn by [view], has to stay clear of. */
    private fun holds(view: View, text: RectF, shape: RectF): Boolean {
        // A field's selection is behind part of its words.
        if (view is EditText && shape.width() < text.width()) return false
        // What scrolls sideways passes close to the edges of what is wider than its window.
        val scroller = generateSequence(view) { it.parent as? View }
            .firstOrNull { it is HorizontalScrollView }
        return scroller == null || shape.width() <= scroller.width
    }

    /** Cut at the side of something that scrolls sideways, as the last recent card is. */
    private fun runsOff(view: View, box: RectF): Boolean {
        if (!shows(view)) return false
        if (view is HorizontalScrollView) {
            val at = bounds(view)
            if (box.centerY() in at.top..at.bottom && (box.left < at.left || box.right > at.right))
                return true
        }
        return view is ViewGroup && (0 until view.childCount).any { runsOff(view.getChildAt(it), box) }
    }

    /** The same words drawn twice, as for a highlight, the second a hair aside to be bold. */
    private fun same(a: RectF, b: RectF) =
        abs(a.left - b.left) <= density && abs(a.top - b.top) <= density &&
            abs(a.right - b.right) <= density && abs(a.bottom - b.bottom) <= density

    private fun drawn(window: View) {
        val bitmap = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ALPHA_8)
        val canvas = Recorder(bitmap)
        try {
            window.draw(canvas)
        } catch (error: RuntimeException) {
            found.add("could not draw: ${error.javaClass.simpleName}")
        }
        bitmap.recycle()
        val frame = bounds(window)
        // The canvas starts at the window's own corner.
        fun at(box: RectF) = under(window, box.centerX() + frame.left, box.centerY() + frame.top)
        val texts = canvas.texts.filter { mark ->
            val view = at(mark.box)
            val box = RectF(mark.box).apply { offset(frame.left, frame.top) }
            !scrolledOut(view, box) && !(mark.over > 1 && runsOff(window, box)) &&
                generateSequence(view) { it.parent as? View }.none(::ignored)
        }
        if (texts.isEmpty()) found.add("no text on the screen")
        val near = NEAR_EDGE * density - 1
        texts.forEachIndexed { i, text ->
            val box = text.box
            // A second, clipped drawing over the same words, as for a highlight, cuts nothing.
            if (text.over > 1 && texts.none { it.over <= 1 && same(it.box, box) }) {
                say(at(box), "drawn text cut off by ${dp(text.over)}dp")
            }
            val shape = canvas.shapes.filter {
                it.order < text.order && it.box.height() >= MARK_HEIGHT * density - 1 &&
                    inside(it.outline!!, box.centerX(), box.centerY()) &&
                    holds(at(box), box, it.box)
            }.minByOrNull { it.box.width() * it.box.height() }
            if (shape != null) {
                val corners = listOf(box.left to box.top, box.right to box.top,
                    box.left to box.bottom, box.right to box.bottom)
                val gap = corners.minOf { (x, y) ->
                    val far = distance(shape.outline!!, x, y)
                    if (inside(shape.outline, x, y)) far else -far
                }
                if (gap < near) {
                    say(at(box), "text ${dp(gap)}dp from the edge of its shape " +
                        "(${dp(box.width())}dp of text in ${dp(shape.box.width())}x" +
                        "${dp(shape.box.height())}dp)")
                }
            }
            for (other in texts.subList(i + 1, texts.size)) {
                val wide = minOf(box.right, other.box.right) - maxOf(box.left, other.box.left)
                val tall = minOf(box.bottom, other.box.bottom) - maxOf(box.top, other.box.top)
                // The same words drawn twice, as when a highlight goes over them, are one.
                if (wide > density && tall > density && !same(box, other.box)) {
                    say(at(box), "drawn text overlaps by ${dp(wide)}x${dp(tall)}dp")
                }
            }
        }
    }

    companion object {
        private fun sheet(view: View): View? {
            if (view.javaClass.simpleName == "SheetPanel") return view
            if (view !is ViewGroup || view.visibility != View.VISIBLE) return null
            return (view.childCount - 1 downTo 0).firstNotNullOfOrNull { sheet(view.getChildAt(it)) }
        }

        /** Watches [activity]'s window; [screen] says which screen it is showing. */
        fun watch(activity: Activity, screen: () -> String) {
            val audit = LayoutAudit(activity, screen)
            val decor = activity.window.decorView
            val run = Runnable {
                val content = decor.findViewById<ViewGroup>(android.R.id.content)
                var window = content?.getChildAt(0) ?: return@Runnable
                // Inside a test window, only the window counts.
                if (TestWindow.active) window = (window as ViewGroup).getChildAt(0)
                // Under a sheet, only the sheet does.
                window = sheet(window) ?: window
                audit.run(window)
            }
            decor.viewTreeObserver.addOnGlobalLayoutListener {
                // Once the layouts of a moment are over.
                decor.removeCallbacks(run)
                decor.postDelayed(run, SETTLE_MS)
            }
        }
    }
}
