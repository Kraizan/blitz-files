package app.blitzfiles.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import app.blitzfiles.R
import app.blitzfiles.core.Perf
import app.blitzfiles.design.Motion
import app.blitzfiles.design.dp
import app.blitzfiles.preview.PlayMark
import kotlin.math.hypot

/** The gap between two photos while swiping, dp. */
private const val GAP = 16
/** How long a photo takes to open from its cell and close into it, and to settle, ms. */
private const val OPEN_MS = 200L
private const val SETTLE_MS = 200L
/** How far a picture may be stretched before tiles are asked for. */
private const val SOFT_AT = 1.1f

/** What the stage asks of the frame around it. */
interface StageHost {
    fun tapped()
    /** The photo [by] places on is now the one on show. */
    fun turned(by: Int)
    /** Dragged down and let go: close into the cell. */
    fun closed()
    /** A video lies still at [box]: its view goes there. Null: it is taken away. */
    fun still(box: Box?)
}

/**
 * Draws the photo on show, its neighbours and the sharp tiles, and feeds the fingers to
 * [PhotoGestures]. Draws from what is in memory: nothing is read, decoded or allocated for it.
 */
@SuppressLint("ViewConstructor")
class PhotoStage(
    context: Context, private val pages: PhotoPages, private val host: StageHost,
) : View(context) {
    lateinit var album: Album
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    val gestures = PhotoGestures(slop,
        ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4f)
    private val tiles = TileLoader { invalidate() }
    private val gap = context.dp(GAP).toFloat()
    private val ground = context.getColor(R.color.viewer_ground)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val target = RectF()

    /** How far open: 0 in the cell, 1 the whole view. */
    private var open = 1f
    private var cell: Box? = null
    /** How the photo just swiped away was left, on the side it left to. */
    private var leftSide = 0
    private var leftZoom = 1f
    private var leftX = 0f
    private var leftY = 0f
    private var camera = Camera(1f, 1f, 1f, 1f)
    private var cameraFor = ""
    private var playing: Drawable? = null
    /** A video's own view lies over the current page, with its own mark. */
    var covered = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var closing = false
        private set

    private val scroller = OverScroller(context)
    private var flinging = false
    private var settleSince = 0L
    private val settleFrom = FloatArray(6)
    private val settleTo = FloatArray(6)
    private var openSince = 0L
    private var openFrom = 1f
    private var openTo = 1f
    private var afterOpen: (() -> Unit)? = null
    private var stopMeasure: (() -> Unit)? = null

    private var tapAt = 0L
    private var tapX = 0f
    private var tapY = 0f
    private val singleTap = Runnable { host.tapped() }

    init {
        isFocusable = true
    }

    /** Shows the album's current photo, growing from [from], or at once. */
    fun open(from: Box?) {
        closing = false
        gestures.reset()
        gestures.page = 0f
        leftSide = 0
        cameraFor = ""
        cell = from
        open = 1f
        if (from != null && Motion.on) animateOpen(0f, 1f, null)
        current()
    }

    fun close(to: Box?, done: () -> Unit) {
        closing = true
        host.still(null)
        removeCallbacks(singleTap)
        stopSettle()
        cell = to
        if (!Motion.on) return done()
        animateOpen(open, 0f, done)
    }

    /** Another photo took the place of the one on show: fitted, in the middle. */
    fun replaced() {
        stopSettle()
        gestures.reset()
        gestures.page = 0f
        leftSide = 0
        current()
    }

    /** The album or what is known of a page has changed. */
    fun current() {
        val page = pages.page(album.current)
        gestures.hasNext = album.at(1) != null
        gestures.hasPrevious = album.at(-1) != null
        if (width > 0 && page != null) {
            val ratio = if (page.ratio > 0f) page.ratio else
                page.picture?.let { it.width.toFloat() / it.height } ?: 1f
            val wide = if (page.width > 0) page.width.toFloat() else width.toFloat()
            val high = if (page.width > 0) page.height.toFloat() else width / ratio
            val key = "$wide $high $width $height ${page.path}"
            if (key != cameraFor) {
                cameraFor = key
                camera = Camera(width.toFloat(), height.toFloat(), wide, high)
                gestures.camera = camera
            }
        }
        play(page?.animated)
        invalidate()
        rested()
    }

    private fun play(next: Drawable?) {
        if (next === playing) return
        (playing as? android.graphics.drawable.Animatable)?.stop()
        playing?.callback = null
        playing = next
        next?.callback = this
        (next as? android.graphics.drawable.Animatable)?.start()
    }

    override fun verifyDrawable(who: Drawable) = who === playing || super.verifyDrawable(who)

    /** Left or come back to: an animation runs only while it is seen. */
    fun running(on: Boolean) {
        val moving = playing as? android.graphics.drawable.Animatable ?: return
        if (on) moving.start() else moving.stop()
    }

    fun release() {
        removeCallbacks(singleTap)
        stopSettle()
        removeCallbacks(opening)
        play(null)
        tiles.clear()
    }

    fun stop() {
        release()
        tiles.stop()
    }

    fun trim() {
        tiles.clear()
        invalidate()
    }

    val tileBytes get() = tiles.bytes

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // The turned phone keeps the zoom, and what was in the middle stays there.
        val zoom = gestures.zoom
        val across = 0.5f - gestures.x / camera.width(zoom)
        val down = 0.5f - gestures.y / camera.height(zoom)
        val zoomed = oldw > 0 && gestures.zoomed
        stopSettle()
        pages.resize(w, h)
        gestures.reset()
        gestures.page = 0f
        cameraFor = ""
        if (::album.isInitialized) current()
        if (!zoomed) return
        gestures.zoom = zoom.coerceAtMost(camera.most)
        gestures.x = camera.clampX((0.5f - across) * camera.width(gestures.zoom), gestures.zoom)
        gestures.y = camera.clampY((0.5f - down) * camera.height(gestures.zoom), gestures.zoom)
        askTiles()
        invalidate()
    }

    private val video get() = pages.page(album.current)?.video == true

    /** Nothing moves: sharp tiles can be asked for, and a video laid over its picture. */
    private fun rested() {
        val still = !closing && open == 1f && gestures.gesture == Gesture.NONE &&
            settleSince == 0L && !flinging && gestures.page == 0f
        val page = if (width > 0) pages.page(album.current) else null
        host.still(if (still && page?.video == true) placed() else null)
        askTiles()
        if (still) {
            stopMeasure?.invoke()
            stopMeasure = null
        }
    }

    private fun placed() = camera.box(gestures.zoom, gestures.x, gestures.y)

    private fun askTiles() {
        if (width == 0 || closing) return
        val page = pages.page(album.current) ?: return
        val sharp = page.sharp ?: return
        if (!page.tiles || page.width == 0) return
        val box = placed()
        if (box.width > sharp.width * SOFT_AT) tiles.show(page, box, width.toFloat(), height.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        if (!::album.isInitialized) return
        val shrink = gestures.closeScale
        val behind = open * (1f - (1f - shrink) * 2f).coerceIn(0f, 1f)
        canvas.drawColor((ground and 0xFFFFFF) or ((255 * behind).toInt() shl 24))
        val shift = gestures.shownPage
        val step = width + gap
        val page = pages.page(album.current) ?: return
        var box = placed()
        if (shrink < 1f || gestures.dragX != 0f) {
            val wide = box.width * shrink
            val high = box.height * shrink
            box = Box(box.left + (box.width - wide) / 2 + gestures.dragX,
                box.top + (box.height - high) / 2 + gestures.dragY, wide, high)
        }
        val from = cell
        if (open < 1f) {
            drawOpening(canvas, page, box, from)
            return
        }
        drawPage(canvas, page, box, shift)
        if (shrink == 1f && !closing) {
            canvas.save()
            canvas.translate(shift, 0f)
            tiles.draw(canvas, box, page.path)
            canvas.restore()
        }
        if (shift != 0f) {
            val side = if (shift < 0) 1 else -1
            val other = album.at(side)?.let(pages::page) ?: return
            drawPage(canvas, other, neighbourBox(other, side), shift + side * step)
        }
    }

    /** From the cell, filled as its thumbnail fills it, to where the photo ends up. */
    private fun drawOpening(canvas: Canvas, page: Page, end: Box, from: Box?) {
        if (from == null) {
            paint.alpha = (255 * open).toInt()
            drawPicture(canvas, page, end)
            paint.alpha = 255
            return
        }
        val content = between(coverOf(from, end.width / end.height), end, open)
        val window = between(from, end, open)
        canvas.save()
        canvas.clipRect(window.left, window.top, window.right, window.bottom)
        drawPicture(canvas, page, content)
        canvas.restore()
    }

    private fun neighbourBox(page: Page, side: Int): Box {
        val ratio = if (page.ratio > 0f) page.ratio else 1f
        val wide = minOf(width.toFloat(), height * ratio)
        val fitted = Box((width - wide) / 2, (height - wide / ratio) / 2, wide, wide / ratio)
        if (side != leftSide || leftZoom <= 1f) return fitted
        val zoomedWide = fitted.width * leftZoom
        val zoomedHigh = fitted.height * leftZoom
        return Box((width - zoomedWide) / 2 + leftX, (height - zoomedHigh) / 2 + leftY,
            zoomedWide, zoomedHigh)
    }

    private fun drawPage(canvas: Canvas, page: Page, box: Box, shift: Float) {
        canvas.save()
        canvas.translate(shift, 0f)
        drawPicture(canvas, page, box)
        if (page.video && page.picture != null && !page.failed && !(covered && page.path == album.current)) {
            PlayMark.draw(canvas, box.left, box.top, box.width.toInt(), box.height.toInt())
        }
        canvas.restore()
    }

    /** Whichever picture there is, where the whole photo goes: a cropped one at its middle. */
    private fun drawPicture(canvas: Canvas, page: Page, box: Box) {
        val moving = page.animated
        if (moving != null && moving === playing) {
            canvas.save()
            canvas.translate(box.left, box.top)
            canvas.scale(box.width / moving.intrinsicWidth, box.height / moving.intrinsicHeight)
            moving.setBounds(0, 0, moving.intrinsicWidth, moving.intrinsicHeight)
            moving.draw(canvas)
            canvas.restore()
            return
        }
        val bitmap: Bitmap = page.picture ?: return
        val shown = cropWithin(box, box.width / box.height, bitmap.width.toFloat() / bitmap.height)
        target.set(shown.left, shown.top, shown.right, shown.bottom)
        canvas.drawBitmap(bitmap, null, target, paint)
    }

    // Fingers

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (closing) return false
        val time = event.eventTime * 1_000_000
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(singleTap)
                stopSettle()
                gestures.down(event.x, event.y, time)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                host.still(null)
                if (!video) pinchFrom(event, -1, true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) {
                    if (!video) pinchFrom(event, -1, false)
                } else {
                    gestures.move(event.x, event.y, time)
                }
                if (gestures.gesture != Gesture.UNDECIDED) host.still(null)
                if (stopMeasure == null && gestures.gesture != Gesture.UNDECIDED) {
                    stopMeasure = Motion.measure("viewer-" + gestures.gesture.name.lowercase())
                }
                askTiles()
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount > 2) pinchFrom(event, event.actionIndex, true)
                else {
                    val left = if (event.actionIndex == 0) 1 else 0
                    gestures.from(event.getX(left), event.getY(left))
                }
            }
            MotionEvent.ACTION_UP -> released(gestures.up(time), event)
            MotionEvent.ACTION_CANCEL -> {
                gestures.up(time)
                released(Release.SETTLE, event)
            }
        }
        return true
    }

    /** The middle of the fingers and how far apart the first two are, leaving one out. */
    private fun pinchFrom(event: MotionEvent, without: Int, start: Boolean) {
        val a = if (without == 0) 1 else 0
        val b = if (without == a + 1) a + 2 else a + 1
        val x = (event.getX(a) + event.getX(b)) / 2
        val y = (event.getY(a) + event.getY(b)) / 2
        val span = hypot(event.getX(a) - event.getX(b), event.getY(a) - event.getY(b))
        if (start) gestures.pinchStart(x, y, span) else gestures.pinch(x, y, span)
    }

    private fun released(release: Release, event: MotionEvent) {
        when (release) {
            Release.TAP -> tap(event.x, event.y, event.eventTime)
            Release.NEXT -> turn(1)
            Release.PREVIOUS -> turn(-1)
            Release.CLOSE -> host.closed()
            Release.FLING -> fling()
            Release.SETTLE -> settle(if (gestures.zoom < 1f) 1f else gestures.zoom,
                camera.clampX(gestures.x, maxOf(1f, gestures.zoom)),
                camera.clampY(gestures.y, maxOf(1f, gestures.zoom)))
        }
    }

    private fun tap(x: Float, y: Float, time: Long) {
        val twice = time - tapAt < ViewConfiguration.getDoubleTapTimeout() &&
            hypot(x - tapX, y - tapY) < slop * 6
        tapAt = if (twice) 0 else time
        tapX = x
        tapY = y
        if (twice && !video) zoomToggle(x, y)
        else {
            postDelayed(singleTap, ViewConfiguration.getDoubleTapTimeout().toLong())
            rested()
        }
    }

    private fun zoomToggle(x: Float, y: Float) {
        if (gestures.zoomed) return settle(1f, 0f, 0f)
        val zoom = camera.doubleTapZoom
        settle(zoom,
            camera.clampX(camera.shiftAbout(x, width / 2f, gestures.x, gestures.zoom, zoom), zoom),
            camera.clampY(camera.shiftAbout(y, height / 2f, gestures.y, gestures.zoom, zoom), zoom))
    }

    /** The photo [by] on comes in from where the finger left it. */
    fun turn(by: Int) {
        if (album.at(by) == null) return settle(1f, 0f, 0f)
        leftSide = -by
        leftZoom = gestures.zoom
        leftX = gestures.x
        leftY = gestures.y
        val from = gestures.shownPage + by * (width + gap)
        gestures.reset()
        gestures.page = from
        host.turned(by)
        current()
        settle(1f, 0f, 0f)
    }

    // Movement by itself

    private fun values(into: FloatArray) {
        into[0] = gestures.zoom
        into[1] = gestures.x
        into[2] = gestures.y
        into[3] = gestures.page
        into[4] = gestures.dragX
        into[5] = gestures.dragY
    }

    private fun take(from: FloatArray) {
        gestures.zoom = from[0]
        gestures.x = from[1]
        gestures.y = from[2]
        gestures.page = from[3]
        gestures.dragX = from[4]
        gestures.dragY = from[5]
    }

    private val between = FloatArray(6)

    private val settling = object : Runnable {
        override fun run() {
            val part = if (!Motion.on) 1f
                else ((Perf.now() - settleSince) / 1e6f / SETTLE_MS).coerceIn(0f, 1f)
            val eased = Motion.ease.getInterpolation(part)
            for (i in between.indices) {
                between[i] = settleFrom[i] + (settleTo[i] - settleFrom[i]) * eased
            }
            take(between)
            invalidate()
            if (part < 1f) postOnAnimation(this) else {
                settleSince = 0
                rested()
            }
        }
    }

    private fun settle(zoom: Float, x: Float, y: Float) {
        stopSettle()
        values(settleFrom)
        settleTo.fill(0f)
        settleTo[0] = zoom
        settleTo[1] = x
        settleTo[2] = y
        settleSince = Perf.now()
        settling.run()
    }

    private val gliding = object : Runnable {
        override fun run() {
            flinging = scroller.computeScrollOffset()
            if (!flinging) return rested()
            gestures.x = scroller.currX.toFloat()
            gestures.y = scroller.currY.toFloat()
            askTiles()
            invalidate()
            postOnAnimation(this)
        }
    }

    private fun fling() {
        val x = camera.mostX(gestures.zoom).toInt()
        val y = camera.mostY(gestures.zoom).toInt()
        scroller.fling(gestures.x.toInt(), gestures.y.toInt(), gestures.velocityX.toInt(),
            gestures.velocityY.toInt(), -x, x, -y, y)
        flinging = true
        postOnAnimation(gliding)
    }

    /** What moves stops where it is, to be taken over. */
    private fun stopSettle() {
        removeCallbacks(settling)
        removeCallbacks(gliding)
        scroller.forceFinished(true)
        settleSince = 0
        flinging = false
    }

    private val opening = object : Runnable {
        override fun run() {
            val part = ((Perf.now() - openSince) / 1e6f / OPEN_MS).coerceIn(0f, 1f)
            open = openFrom + (openTo - openFrom) * Motion.ease.getInterpolation(part)
            invalidate()
            if (part < 1f) postOnAnimation(this) else {
                open = openTo
                val after = afterOpen
                afterOpen = null
                if (after != null) after() else rested()
            }
        }
    }

    private fun animateOpen(from: Float, to: Float, after: (() -> Unit)?) {
        removeCallbacks(opening)
        open = from
        openFrom = from
        openTo = to
        openSince = Perf.now()
        afterOpen = after
        postOnAnimation(opening)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        fun add(id: Int, label: Int) = info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(id, context.getString(label)))
        if (!::album.isInitialized) return
        if (album.at(1) != null) add(R.id.action_next, R.string.next_photo)
        if (album.at(-1) != null) add(R.id.action_previous, R.string.previous_photo)
        add(R.id.action_zoom, R.string.zoom)
        add(AccessibilityNodeInfo.ACTION_CLICK, R.string.show_bars)
        add(AccessibilityNodeInfo.ACTION_DISMISS, R.string.close)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            R.id.action_next -> turn(1)
            R.id.action_previous -> turn(-1)
            R.id.action_zoom -> zoomToggle(width / 2f, height / 2f)
            AccessibilityNodeInfo.ACTION_CLICK -> host.tapped()
            AccessibilityNodeInfo.ACTION_DISMISS -> host.closed()
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}
