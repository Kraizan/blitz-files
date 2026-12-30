package app.blitzfiles.view.audio

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import app.blitzfiles.core.Perf
import app.blitzfiles.core.parentPath
import app.blitzfiles.core.nameIn

/** How far back and on one tap goes, ms. */
private const val SKIP_MS = 10_000L

/**
 * The one audio player and its queue: ExoPlayer with only what local audio files need. Made at
 * the first audio file, [release]d when the player is closed. Main thread.
 */
@OptIn(UnstableApi::class)
class AudioPlayer(context: Context) : Player.Listener {
    private val app = context.applicationContext

    val player: ExoPlayer = ExoPlayer.Builder(app, renderers(), sources())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setSeekBackIncrementMs(SKIP_MS)
        .setSeekForwardIncrementMs(SKIP_MS)
        .setBandwidthMeter(NoNetwork)
        // No wake lock, and so no permission for one.
        .setWakeMode(C.WAKE_MODE_NONE)
        .build()
        .also { it.addListener(this) }

    /** Told that a file wouldn't play. */
    var onUnplayable: () -> Unit = {}
    /** The file on show wouldn't play. */
    var broken = false
        private set
    private var unplayable = 0
    /** Counts taps, so that a queue worked out for an earlier one is dropped. */
    var asked = 0
        private set
    private var startedAt = 0L

    private fun renderers() = RenderersFactory { handler: Handler, _, audio, _, _ ->
        arrayOf<Renderer>(
            MediaCodecAudioRenderer(app, MediaCodecSelector.DEFAULT, handler, audio))
    }

    private fun sources() = ProgressiveMediaSource.Factory({ FdSource() }, ExtractorsFactory {
        arrayOf<Extractor>(
            Mp3Extractor(Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING),
            Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED),
            FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED),
            AdtsExtractor(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING),
            OggExtractor(), FlacExtractor(), WavExtractor())
    })

    private fun item(path: ByteArray) = MediaItem.fromUri(addressOf(path))

    /** [path] starts at once, alone, until [fill] brings the others of its list. */
    fun play(path: ByteArray): Int {
        startedAt = Perf.now()
        broken = false
        unplayable = 0
        player.setMediaItem(item(path))
        player.prepare()
        player.play()
        return ++asked
    }

    /** The whole list, in its order: what is playing carries on in its place in it. */
    fun fill(request: Int, all: List<ByteArray>) {
        if (request != asked || player.mediaItemCount != 1) return
        val current = path ?: return
        val at = all.indexOfFirst { it.contentEquals(current) }
        if (at < 0) return
        player.addMediaItems(0, all.subList(0, at).map(::item))
        player.addMediaItems(all.subList(at + 1, all.size).map(::item))
        // It failed before there was anything to go on to.
        if (broken) skip()
    }

    /** The file on show. */
    val path get() = player.currentMediaItem?.localConfiguration?.uri?.let(::pathOf)
    val name get() = path?.let { String(nameIn(it), Charsets.UTF_8) }.orEmpty()
    val folder get() = path?.let { String(nameIn(parentPath(it)), Charsets.UTF_8) }.orEmpty()

    private fun skip() {
        if (!skipsOn(unplayable, player.hasNextMediaItem())) return
        player.seekToNextMediaItem()
        player.prepare()
        player.play()
    }

    override fun onPlayerError(error: PlaybackException) {
        // The code only: the message would name the file.
        Perf.log("media failed code=${error.errorCode}")
        broken = true
        unplayable++
        onUnplayable()
        skip()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        broken = false
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_READY) return
        unplayable = 0
        broken = false
        if (startedAt != 0L) Perf.log("media ready ms=${Perf.ms(startedAt)}")
        startedAt = 0
    }

    fun release() {
        asked++
        player.release()
    }

    /** Local files have no bandwidth to measure, and the library's own would watch the network. */
    private object NoNetwork : BandwidthMeter {
        override fun getBitrateEstimate() = 0L
        override fun getTransferListener() = null
        override fun addEventListener(
            eventHandler: Handler, eventListener: BandwidthMeter.EventListener) {}
        override fun removeEventListener(eventListener: BandwidthMeter.EventListener) {}
    }
}
