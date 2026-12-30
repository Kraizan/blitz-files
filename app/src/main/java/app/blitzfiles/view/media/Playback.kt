package app.blitzfiles.view.media

import app.blitzfiles.core.openForReading
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.View
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Work

/** A file that isn't showing or playing by now is one this phone can't play, ms. */
private const val LOAD_TIMEOUT_MS = 4500L
/** A seek that has said nothing for this long is taken to be over, ms. */
private const val SEEK_STUCK_MS = 2000L
/** How often the position is read while somebody is looking, ms. */
private const val TICK_MS = 250L
/** A decoder thread busy this long with one thing is left behind, and another takes over. */
private const val HUNG_MS = 4000L

/**
 * The player of videos: state, decoder, sound focus, seeking and position.
 * Main thread only; the decoder is touched on a thread of its own, in order. Only one decoder is
 * alive in the process: an instance that loads takes it from the one that had it.
 */
class Playback(context: Context) {
    private val app = context.applicationContext

    var model = PlayModel()
        private set
    var positionMs = 0
        private set
    var durationMs = 0
        private set
    var videoWidth = 0
        private set
    var videoHeight = 0
        private set
    var path: ByteArray? = null
        private set

    var muted = false
        set(value) {
            if (field == value) return
            field = value
            val loaded = generation
            onDecoder(loaded) { it.volume(value) }
            reconcile(model)
        }

    /** A finger is dragging the position: nothing moves but what it asks for. */
    var scrubbing = false
        set(value) {
            if (field == value) return
            field = value
            reconcile(model)
        }

    /** Position is read only while one of these is on screen. */
    val watchers = ArrayList<View>()
    private val listeners = ArrayList<() -> Unit>()
    var onFailed: () -> Unit = {}
    var onEnded: () -> Unit = {}
    var onSize: (Int, Int) -> Unit = { _, _ -> }
    /** Where a file was left, told when its decoder goes. */
    var onLeft: (ByteArray, Int) -> Unit = { _, _ -> }
    /** For video: make somewhere to draw and give it to [attach] with the same number. */
    var onNeedsSurface: (Int) -> Unit = {}

    private var generation = 0
    private var startedAt = 0L
    private var shown = false
    private var running = false
    private val gate = SeekGate()
    private var seekStartedAt = 0L

    private val audio = app.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()
    private var hasFocus = false
    private var focusAsked = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change -> focusChanged(change) }, Work.main)
        .build()

    private var noisyRegistered = false
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }

    private val timeout = Runnable { fail("timeout") }
    private val seekStuck = Runnable { seekDone() }
    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            ticking = false
            if (!model.playing || watchers.none { it.isShown }) return
            readPosition(::show)
            refresh()
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /** Takes a new file. With [load] false it waits, without a decoder, for [play]. */
    fun open(file: ByteArray, startAt: Int, play: Boolean, load: Boolean = true) {
        dispatch(PlayEvent.Stop)
        path = file
        positionMs = maxOf(0, startAt)
        durationMs = 0
        videoWidth = 0
        videoHeight = 0
        dispatch(if (load) PlayEvent.Open(play) else PlayEvent.Wait)
    }

    /** Loads a suspended file again, paused at where it was. */
    fun reload() {
        if (model.phase == Phase.UNLOADED) dispatch(PlayEvent.Open(false))
    }

    fun play() {
        if (model.phase == Phase.ENDED) positionMs = 0
        // Asked again, as a call may have taken the sound since.
        hasFocus = false
        dispatch(PlayEvent.Play)
    }

    fun pause() = dispatch(PlayEvent.Pause)

    fun toggle() = if (model.wantsPlay) pause() else play()

    fun suspend() = dispatch(PlayEvent.Suspend)

    fun stop() {
        dispatch(PlayEvent.Stop)
        path = null
    }

    /** [exact] goes to the very frame; otherwise to the nearest key frame, which is quick. */
    fun seek(ms: Int, exact: Boolean = true) {
        if (model.phase == Phase.NONE || model.phase == Phase.FAILED) return
        positionMs = skipped(ms, 0, durationMs)
        dispatch(PlayEvent.Seek)
        if (model.phase == Phase.READY) gate.request(SeekTo(positionMs, exact))?.let(::send)
        changed()
    }

    fun skip(by: Int) {
        if (model.phase != Phase.READY || gate.busy) return seek(skipped(positionMs, by, durationMs))
        readPosition { seek(skipped(it, by, durationMs)) }
    }

    /** Reads where the decoder is, and hands it over on the main thread if nothing has changed. */
    private fun readPosition(then: (Int) -> Unit) {
        val loaded = generation
        onDecoder(loaded) { decoder ->
            val at = decoder.player.currentPosition
            Work.main.post { if (loaded == generation && !gate.busy && !scrubbing) then(at) }
        }
    }

    private fun show(at: Int) {
        positionMs = at
        changed()
    }

    /** Starts reading the position again, after a watcher came into view. */
    fun refresh() {
        if (ticking || !model.playing || watchers.none { it.isShown }) return
        ticking = true
        Work.main.postDelayed(tick, TICK_MS)
    }

    /** The surface asked for with [onNeedsSurface]. It is this class's to release from here on. */
    fun attach(number: Int, texture: SurfaceTexture) {
        if (number != generation || model.phase != Phase.LOADING) texture.release()
        else submit(texture)
    }

    /** A picture from load [number] is on the screen. True the first time for the current one. */
    fun drew(number: Int): Boolean {
        if (number != generation || shown) return false
        shown = true
        Work.main.removeCallbacks(timeout)
        Perf.log("media firstFrame ms=${Perf.ms(startedAt)}")
        return true
    }

    private fun dispatch(event: PlayEvent) {
        val before = model
        model = before.on(event)
        reconcile(before)
    }

    /** Brings decoder, sound focus and clock in line with [model]. */
    private fun reconcile(before: PlayModel) {
        if (model.phase == Phase.LOADING && before.phase != Phase.LOADING) load()
        if (before.phase.holdsDecoder && !model.phase.holdsDecoder) release()
        if (!takeSound()) return
        val run = model.playing && !scrubbing
        if (run != running && model.phase == Phase.READY) {
            val loaded = generation
            onDecoder(loaded) { if (run) it.player.start() else it.player.pause() }
            // The last tick is behind, and may have had nobody to tell.
            if (!run) readPosition(::show)
        }
        running = run && model.phase == Phase.READY
        refresh()
        changed()
    }

    /** False if the sound was refused, in which case a pause has already been dealt with. */
    private fun takeSound(): Boolean {
        val audible = model.playing && !muted
        if (audible && !hasFocus) {
            focusAsked = true
            hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) {
                Perf.log("media focusRefused")
                pause()
                return false
            }
        } else if (focusAsked && (muted || !model.wantsPlay && !model.resumeOnFocus)) {
            focusAsked = false
            hasFocus = false
            audio.abandonAudioFocusRequest(focus)
        }
        if (audible != noisyRegistered) {
            noisyRegistered = audible
            if (audible) app.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            else app.unregisterReceiver(noisy)
        }
        return true
    }

    private fun focusChanged(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                dispatch(PlayEvent.FocusGained)
            }
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                dispatch(PlayEvent.FocusLost(change == AudioManager.AUDIOFOCUS_LOSS))
            }
            // Android lowers the volume by itself.
        }
    }

    private fun load() {
        active?.takeIf { it !== this }?.suspend()
        active = this
        generation = ++generations
        startedAt = Perf.now()
        shown = false
        running = false
        gate.reset()
        Work.main.removeCallbacks(timeout)
        Work.main.postDelayed(timeout, LOAD_TIMEOUT_MS)
        onNeedsSurface(generation)
    }

    private fun submit(texture: SurfaceTexture) {
        val file = path ?: return
        send(Command.Load(this, generation, file, texture, muted, attributes))
    }

    private fun release() {
        running = false
        gate.reset()
        Work.main.removeCallbacks(timeout)
        Work.main.removeCallbacks(seekStuck)
        if (active === this) send(Command.Release)
    }

    private fun fail(reason: String) {
        if (!model.phase.holdsDecoder) return
        Perf.log("media failed reason=$reason ms=${Perf.ms(startedAt)}")
        dispatch(PlayEvent.Failed)
        onFailed()
    }

    private fun send(seek: SeekTo) {
        val loaded = generation
        seekStartedAt = Perf.now()
        Work.main.removeCallbacks(seekStuck)
        Work.main.postDelayed(seekStuck, SEEK_STUCK_MS)
        onDecoder(loaded) {
            it.player.seekTo(seek.ms.toLong(),
                if (seek.exact) MediaPlayer.SEEK_CLOSEST else MediaPlayer.SEEK_CLOSEST_SYNC)
        }
    }

    private fun seekDone() {
        Work.main.removeCallbacks(seekStuck)
        gate.done()?.let(::send)
    }

    private fun changed() {
        for (i in listeners.indices) listeners[i]()
    }

    // What the decoder says, each about one load.

    private fun prepared(number: Int, duration: Int) {
        if (number != generation) return
        durationMs = maxOf(0, duration)
        // A paused video may draw nothing until it is played or moved.
        if (!model.wantsPlay) Work.main.removeCallbacks(timeout)
        val silent = muted
        onDecoder(number) { it.volume(silent) }
        if (positionMs > 0) gate.request(SeekTo(skipped(positionMs, 0, durationMs), true))?.let(::send)
        dispatch(PlayEvent.Prepared)
    }

    private fun sized(number: Int, width: Int, height: Int) {
        if (number != generation || width <= 0 || height <= 0) return
        videoWidth = width
        videoHeight = height
        onSize(width, height)
        changed()
    }

    private fun sought(number: Int) {
        if (number != generation || !gate.busy) return
        Perf.log("media seek ms=${Perf.ms(seekStartedAt)}")
        seekDone()
    }

    private fun completed(number: Int) {
        if (number != generation) return
        positionMs = durationMs
        running = false
        dispatch(PlayEvent.Ended)
        onEnded()
    }

    private fun failed(number: Int, reason: String) {
        if (number == generation) fail(reason)
    }

    private fun released(number: Int, file: ByteArray, at: Int) {
        val current = number == generation && file === path
        val ended = current && model.phase == Phase.ENDED
        onLeft(file, if (ended) 0 else at)
        if (current && model.phase == Phase.UNLOADED) {
            positionMs = at
            changed()
        }
    }

    private sealed interface Command {
        class Load(
            val owner: Playback, val number: Int, val path: ByteArray,
            val texture: SurfaceTexture?, val muted: Boolean, val attributes: AudioAttributes,
        ) : Command

        data object Release : Command
    }

    /** The live decoder. Its thread only. */
    private class Decoder(val load: Command.Load, val player: MediaPlayer) {
        var surface: Surface? = null
        var prepared = false
        var done = false

        fun volume(muted: Boolean) {
            val level = if (muted) 0f else 1f
            player.setVolume(level, level)
        }
    }

    private companion object {
        /** The instance that holds, or last held, the decoder. Main thread. */
        var active: Playback? = null
        var generations = 0

        /** A decoder thread and what it holds. */
        private class Lane {
            val handler = Handler(HandlerThread("blitz-media").apply { start() }.looper)
            /** This thread only. */
            var live: Decoder? = null
            /** When what it is doing began, or 0. */
            @Volatile
            var busySince = 0L

            fun post(work: (Lane) -> Unit) {
                handler.post {
                    busySince = Perf.now()
                    work(this)
                    busySince = 0
                }
            }
        }

        private var current: Lane? = null
        private val commands = Latest<Command>()

        /** Main thread. A call that never returns, in a decoder, must not stop all later ones. */
        private fun lane(): Lane {
            val had = current
            val since = had?.busySince ?: 0
            if (had != null && (since == 0L || (Perf.now() - since) / 1_000_000 < HUNG_MS)) return had
            if (had != null) {
                Perf.log("media decoderHung")
                had.handler.looper.quit()
            }
            return Lane().also { current = it }
        }

        private fun send(command: Command) {
            val dropped = commands.put(command)
            lane().post { lane ->
                (dropped as? Command.Load)?.texture?.release()
                val next = commands.take() ?: return@post
                close(lane)
                if (next is Command.Load) create(lane, next)
            }
        }

        /** Runs [block] on the decoder of load [number], if it is still there and ready. */
        private fun onDecoder(number: Int, block: (Decoder) -> Unit) {
            lane().post { lane ->
                val decoder = lane.live ?: return@post
                if (decoder.load.number != number || !decoder.prepared) return@post
                try {
                    block(decoder)
                } catch (e: IllegalStateException) {
                    Work.main.post { decoder.load.owner.failed(number, "state") }
                }
            }
        }

        private fun create(lane: Lane, load: Command.Load) {
            val owner = load.owner
            val number = load.number
            // Made here, so that its callbacks arrive on this thread.
            val player = MediaPlayer()
            val decoder = Decoder(load, player)
            lane.live = decoder
            try {
                player.setAudioAttributes(load.attributes)
                load.texture?.let { decoder.surface = Surface(it).also(player::setSurface) }
                player.setOnPreparedListener {
                    decoder.prepared = true
                    decoder.volume(load.muted)
                    val duration = it.duration
                    Work.main.post { owner.prepared(number, duration) }
                }
                player.setOnVideoSizeChangedListener { _, width, height ->
                    Work.main.post { owner.sized(number, width, height) }
                }
                player.setOnSeekCompleteListener { Work.main.post { owner.sought(number) } }
                player.setOnCompletionListener { Work.main.post { owner.completed(number) } }
                player.setOnErrorListener { _, what, extra ->
                    decoder.done = true
                    Work.main.post { owner.failed(number, "error_${what}_$extra") }
                    true
                }
                checkNotNull(openForReading(load.path)).use {
                    player.setDataSource(it.fileDescriptor)
                }
                player.prepareAsync()
            } catch (e: Exception) {
                // The class only: the message would name the file.
                val reason = e.javaClass.simpleName
                Work.main.post { owner.failed(number, reason) }
            }
        }

        private fun close(lane: Lane) {
            val decoder = lane.live ?: return
            lane.live = null
            val load = decoder.load
            var at = -1
            if (decoder.prepared && !decoder.done) {
                try {
                    at = decoder.player.currentPosition
                    logMetrics(decoder.player)
                } catch (e: IllegalStateException) {
                    Perf.log("media closeState")
                }
            }
            decoder.player.release()
            decoder.surface?.release()
            load.texture?.release()
            if (at >= 0) Work.main.post { load.owner.released(load.number, load.path, at) }
        }

        private fun logMetrics(player: MediaPlayer) {
            val metrics = player.metrics ?: return
            Perf.log("media decoder" +
                " video=${metrics.getString(MediaPlayer.MetricsConstants.CODEC_VIDEO)}" +
                " audio=${metrics.getString(MediaPlayer.MetricsConstants.CODEC_AUDIO)}" +
                " frames=${metrics.get(MediaPlayer.MetricsConstants.FRAMES)}" +
                " dropped=${metrics.get(MediaPlayer.MetricsConstants.FRAMES_DROPPED)}")
        }
    }
}
