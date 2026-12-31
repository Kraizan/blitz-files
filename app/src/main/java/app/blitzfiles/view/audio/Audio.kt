package app.blitzfiles.view.audio

import app.blitzfiles.design.style
import app.blitzfiles.design.TextStyle
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.graphics.Path
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerControlView
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.DOT
import app.blitzfiles.core.Work
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.slanted
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.ceil

/** The most pixels of a cover's longer side that are kept. */
private const val COVER_MOST = 1080

/**
 * The player as it is seen: the mini player over the search field, and the full one in a sheet.
 * Made at the first audio file.
 */
@OptIn(UnstableApi::class)
class Audio(private val activity: Activity, private val views: BrowserViews) : Player.Listener {
    private var audio: AudioPlayer? = null
    private var mini: Mini? = null
    private var full: PlayerControlView? = null
    private var art: Bitmap? = null
    private var artOf: ByteArray? = null

    init {
        kept?.let { attach(it) }
        kept = null
    }

    /** Plays [path] now; [others], run off the main thread, gives the list it came from. */
    fun play(path: ByteArray, others: () -> List<ByteArray>) {
        val player = audio ?: AudioPlayer(activity).also(::attach)
        val request = player.play(path)
        Thread({
            val all = others()
            Work.main.post { if (audio === player) player.fill(request, all) }
        }, "blitz-queue").start()
    }

    private fun attach(player: AudioPlayer) {
        audio = player
        player.onUnplayable = {
            views.say(R.string.media_cannot_play)
            describe()
        }
        player.player.addListener(this)
        val shown = mini ?: Mini().also {
            mini = it
            views.addPlayer(it)
        }
        shown.controls.player = player.player
        shown.visibility = View.VISIBLE
        describe()
    }

    /** The x: everything of it goes. */
    fun close() {
        if (full != null) views.hideSheet()
        audio?.let {
            it.player.removeListener(this)
            mini?.controls?.player = null
            it.release()
        }
        audio = null
        art = null
        artOf = null
        mini?.let {
            it.visibility = View.GONE
            views.playerGone()
        }
    }

    /** Blitz is left: the sound stops. */
    fun pause() {
        audio?.player?.pause()
    }

    fun destroy() {
        val player = audio ?: return
        if (!activity.isChangingConfigurations) return close()
        // A new theme or font size: the next activity takes the player over, still playing.
        player.player.removeListener(this)
        player.onUnplayable = {}
        mini?.controls?.player = null
        full?.player = null
        kept = player
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) describe()
    }

    /** Title, who it is by or where it is, the cover, the place in the queue and the speed. */
    private fun describe() {
        val player = audio ?: return
        val tags = player.player.mediaMetadata
        val path = player.path
        readArt(path, tags.artworkData)
        val title = tags.title?.takeIf { it.isNotBlank() } ?: player.name
        val artist = tags.artist?.takeIf { it.isNotBlank() }
        val album = tags.albumTitle?.takeIf { it.isNotBlank() }
        val failed = if (player.broken) activity.getString(R.string.media_cannot_play) else null
        mini?.let {
            fill(it, title, failed ?: artist ?: player.folder, player.name)
            it.contentDescription = activity.getString(R.string.media_player) + ", " + title
        }
        val sheet = full ?: return
        val by = listOfNotNull(artist, album).joinToString(DOT)
        fill(sheet, title, failed ?: by.ifEmpty { player.folder }, player.name)
        sheet.findViewById<TextView>(R.id.player_of).apply {
            val count = player.player.mediaItemCount
            visibility = if (count > 1) View.VISIBLE else View.GONE
            text = activity.getString(R.string.view_position,
                player.player.currentMediaItemIndex + 1, count)
        }
        sheet.findViewById<TextView>(R.id.player_speed).apply {
            val speed = speedLabel(player.player.playbackParameters.speed)
            text = speed
            contentDescription = activity.getString(R.string.media_speed, speed)
        }
    }

    private fun fill(into: View, title: CharSequence, sub: CharSequence, name: String) {
        fun set(id: Int, value: CharSequence) {
            val view = into.findViewById<TextView>(id)
            if (view.text.toString() != value.toString()) view.text = value
        }
        set(R.id.player_title, title)
        set(R.id.player_sub, sub)
        into.findViewById<CoverView>(R.id.player_cover).show(name, art)
    }

    /** The tags' picture is decoded off the main thread, once for a file. */
    private fun readArt(path: ByteArray?, data: ByteArray?) {
        if (path == null || data == null) {
            if (path?.contentEquals(artOf) != true) {
                art = null
                artOf = null
            }
            return
        }
        if (path.contentEquals(artOf)) return
        art = null
        artOf = path
        Work.text.post {
            val cover = try {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(data))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val longer = maxOf(info.size.width, info.size.height)
                    if (longer > COVER_MOST) decoder.setTargetSampleSize(longer / COVER_MOST + 1)
                }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
            Work.main.post {
                if (artOf === path) {
                    art = cover
                    describe()
                }
            }
        }
    }

    private fun openFull() {
        val player = audio ?: return
        if (full != null) return
        val view = LayoutInflater.from(activity)
            .inflate(R.layout.player_full, null) as PlayerControlView
        view.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause).background =
            Slant(activity.getColor(R.color.spark), activity.dp(Style.CORNER).toFloat(),
                activity.dp(Style.CORNER).toFloat())
        view.findViewById<View>(R.id.player_speed).setOnClickListener {
            player.player.setPlaybackSpeed(nextSpeed(player.player.playbackParameters.speed))
        }
        view.findViewById<TextView>(R.id.player_title).style(TextStyle.SUBJECT_LARGE)
        view.findViewById<TextView>(R.id.player_sub).style(TextStyle.DETAIL)
        for (id in listOf(R.id.player_of, androidx.media3.ui.R.id.exo_position,
            androidx.media3.ui.R.id.exo_duration)) {
            view.findViewById<TextView>(id).style(TextStyle.LABEL)
        }
        view.findViewById<TextView>(R.id.player_speed).style(TextStyle.NAME_SMALL)
        full = view
        view.player = player.player
        views.sheets.custom(activity.getString(R.string.media_player), view) {
            view.player = null
            full = null
        }
        describe()
    }

    /**
     * The mini player: the field's panel, both ends on its slant. A tap, or a drag up, opens the full one; its
     * own buttons keep their taps.
     */
    private inner class Mini : FrameLayout(activity) {
        val controls = LayoutInflater.from(activity)
            .inflate(R.layout.player_mini, this, false) as PlayerControlView
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f

        init {
            addView(controls)
            findViewById<TextView>(R.id.player_title).style(TextStyle.NAME_SMALL)
            findViewById<TextView>(R.id.player_sub).style(TextStyle.LABEL)
            setBackgroundColor(activity.getColor(R.color.player))
            outlineProvider = object : ViewOutlineProvider() {
                private val shape = Path()

                override fun getOutline(view: View, outline: Outline) {
                    val cut = Frame.leftIn(0f, view.height.toFloat())
                    shape.slanted(0f, 0f, view.width.toFloat(), view.height.toFloat(), cut, cut)
                    outline.setPath(shape)
                }
            }
            clipToOutline = true
            isFocusable = true
            foreground = null
            setOnClickListener { openFull() }
            findViewById<ImageButton>(R.id.player_close).setOnClickListener { close() }
        }

        /** The cover keeps clear of the left slant, and the line starts and ends inside both. */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val cover = controls.findViewById<View>(R.id.player_cover)
            val row = cover.parent as View
            val line = controls.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
            val high = measuredHeight.toFloat()
            val top = (measuredHeight - cover.measuredHeight) / 2f
            val start = Frame.leftIn(top, high).toInt() + activity.dp(Space.TIGHT)
            val end = Frame.leftIn(0f, high).toInt()
            val params = line.layoutParams as MarginLayoutParams
            // The left slant is this far in at the line's own top.
            val from = ceil(Frame.leftIn(high - line.measuredHeight, high)).toInt() + activity.dp(1)
            if (row.paddingStart == start && params.marginEnd == end &&
                params.marginStart == from) return
            params.marginStart = from
            row.setPaddingRelative(start, row.paddingTop, row.paddingEnd, row.paddingBottom)
            params.marginEnd = end
            line.layoutParams = params
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun draggedUp(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = event.x
                downY = event.y
            }
            return event.actionMasked == MotionEvent.ACTION_MOVE && downY - event.y > slop &&
                downY - event.y > abs(event.x - downX)
        }

        override fun onInterceptTouchEvent(event: MotionEvent) = draggedUp(event)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (draggedUp(event)) {
                isPressed = false
                openFull()
                return true
            }
            return super.onTouchEvent(event)
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK, activity.getString(R.string.media_open_player)))
        }
    }

    companion object {
        /** A player between two activities. */
        private var kept: AudioPlayer? = null

        val waiting get() = kept != null
    }
}
