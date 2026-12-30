package app.blitzfiles.view.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import app.blitzfiles.R
import app.blitzfiles.core.keyOf
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp

/** The play mark's disc and triangle, dp, and the disc's strength of 255. */
private const val MARK_SIDE = 64
private const val MARK_ARROW = 22
private const val MARK_ALPHA = 190

/**
 * Video laid over its preview picture, see-through until its first frame is drawn. A TextureView
 * rather than a SurfaceView: on Android 11 to 13 a SurfaceView can't be made see-through, so it
 * would cut a black hole over the preview, and a TextureView moves, fades and clips with the page.
 * The price is GPU composition (more battery) and HDR shown as SDR.
 */
@SuppressLint("ViewConstructor")
class VideoPane(context: Context) : ViewGroup(context) {
    var onTap: () -> Unit = {}
    var onFirstFrame: () -> Unit = {}
    var onEnded: () -> Unit = {}
    var onFailed: () -> Unit = {}
    var onSize: (width: Int, height: Int) -> Unit = { _, _ -> }

    val playback = Playback(context)
    private var picture: TextureView? = null
    private val mark = PlayMark(context)
    private var leftPaused = false

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent) = performClick()

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val side = third(e.x, width)
            if (side != 0) playback.skip(side * SKIP_MS)
            return true
        }
    })

    init {
        keepScreenOn = false
        isFocusable = true
        contentDescription = context.getString(R.string.media_video)
        addView(mark)
        mark.visibility = GONE
        mark.setOnClickListener { play() }
        setOnClickListener { onTap() }
        playback.onNeedsSurface = ::newPicture
        playback.onFailed = { onFailed() }
        playback.onEnded = { onEnded() }
        playback.onSize = { width, height ->
            requestLayout()
            onSize(width, height)
        }
        playback.onLeft = { path, at -> positions.replace(keyOf(path), at) }
        playback.addListener(::showState)
    }

    /** The user opened this video, or pressed play on it: it starts, with sound. */
    fun play(path: ByteArray, startAt: Int = 0) = take(path, startAt, opened = true)

    /**
     * The user swiped to this video. It starts if the one before was playing, and otherwise waits
     * with a play mark. Call [stop] on the pane that had that one first.
     */
    fun arrive(path: ByteArray, startAt: Int = 0) = take(path, startAt, opened = false)

    private fun take(path: ByteArray, startAt: Int, opened: Boolean) {
        leaveCurrent()
        if (opened) soundOff = false
        // Read only now: leaving the last video is what says whether it was playing.
        val start = opened || wasPlaying
        leftPaused = false
        removePicture()
        playback.muted = soundOff
        val from = if (startAt > 0) startAt else positions[keyOf(path)] ?: 0
        playback.open(path, from, play = start, load = start)
    }

    fun play() = playback.play()

    fun pause() = playback.pause()

    /** Frees the decoder at once. The place is remembered until [closeViewer]. */
    fun stop() {
        leaveCurrent()
        leftPaused = false
        playback.stop()
    }

    private fun leaveCurrent() {
        val path = playback.path ?: return
        val model = playback.model
        positions[keyOf(path)] = if (model.phase == Phase.ENDED) 0 else playback.positionMs
        wasPlaying = model.wantsPlay
        soundOff = playback.muted
    }

    private fun newPicture(number: Int) {
        removePicture()
        // A new one each time: an old one would still show the last video's frame.
        val view = TextureView(context)
        view.isOpaque = false
        view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) =
                playback.attach(number, texture)

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) {}

            // The player releases it, after it has let go of it.
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = false

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                if (playback.drew(number)) onFirstFrame()
            }
        }
        picture = view
        addView(view, 0)
    }

    private fun removePicture() {
        picture?.let(::removeView)
        picture = null
    }

    private fun showState() {
        val model = playback.model
        if (!model.phase.holdsDecoder) removePicture()
        keepScreenOn = model.playing
        val waiting = !model.wantsPlay && !playback.scrubbing &&
            model.phase != Phase.NONE && model.phase != Phase.FAILED
        mark.visibility = if (waiting) VISIBLE else GONE
        stateDescription = context.getString(
            if (model.wantsPlay) R.string.media_playing else R.string.media_paused)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            if (playback.model.phase.holdsDecoder) {
                leftPaused = true
                playback.suspend()
            }
        } else if (leftPaused) {
            leftPaused = false
            playback.reload()
        }
    }

    override fun onDetachedFromWindow() {
        playback.suspend()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        val side = MeasureSpec.makeMeasureSpec(
            context.dp(MARK_SIDE).coerceAtLeast(context.dp(Space.TOUCH)), MeasureSpec.EXACTLY)
        mark.measure(side, side)
        picture?.let {
            val (w, h) = fitted(width, height, playback.videoWidth, playback.videoHeight)
            it.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (child in listOfNotNull(picture, mark)) {
            val x = (r - l - child.measuredWidth) / 2
            val y = (b - t - child.measuredHeight) / 2
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = gestures.onTouchEvent(event)

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        fun action(id: Int, label: String) =
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(id, label))
        val seconds = SKIP_MS / 1000
        action(R.id.media_toggle, context.getString(
            if (playback.model.wantsPlay) R.string.media_pause else R.string.media_play))
        action(R.id.media_back, context.getString(R.string.media_back, seconds))
        action(R.id.media_on, context.getString(R.string.media_on, seconds))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            R.id.media_toggle -> playback.toggle()
            R.id.media_back -> playback.skip(-SKIP_MS)
            R.id.media_on -> playback.skip(SKIP_MS)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    /** A disc with a triangle. */
    private class PlayMark(context: Context) : View(context) {
        private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(R.color.play_disc)
            alpha = MARK_ALPHA
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.play_mark) }
        private val arrow = Path()

        init {
            contentDescription = context.getString(R.string.media_play)
            isFocusable = true
        }

        override fun onDraw(canvas: Canvas) {
            val x = width / 2f
            val y = height / 2f
            canvas.drawCircle(x, y, minOf(x, y), disc)
            val side = context.dp(MARK_ARROW).toFloat()
            arrow.rewind()
            arrow.moveTo(x - side / 3, y - side / 2)
            arrow.lineTo(x + side * 2 / 3, y)
            arrow.lineTo(x - side / 3, y + side / 2)
            arrow.close()
            canvas.drawPath(arrow, fill)
        }

        override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
    }

    companion object {
        private val positions = HashMap<String, Int>()
        private var wasPlaying = false
        private var soundOff = false

        /** The viewer has closed: places and the carried-over playing are forgotten. */
        fun closeViewer() {
            positions.clear()
            wasPlaying = false
            soundOff = false
        }
    }
}
