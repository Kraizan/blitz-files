package app.blitzfiles.view.media

/** Where a player is. Nothing in this file needs Android. */
enum class Phase {
    /** No file. */
    NONE,
    /** A file and a position, and no decoder: waiting to be started, or left. */
    UNLOADED,
    LOADING,
    READY,
    ENDED,
    FAILED;

    val holdsDecoder get() = this == LOADING || this == READY || this == ENDED
}

sealed interface PlayEvent {
    /** A new file, to be loaded now. */
    data class Open(val play: Boolean) : PlayEvent
    /** A new file, to be left alone until asked for. */
    data object Wait : PlayEvent
    data object Prepared : PlayEvent
    data object Play : PlayEvent
    /** By the user, or because headphones went. */
    data object Pause : PlayEvent
    /** A call or another player; [forGood] if it won't hand the sound back. */
    data class FocusLost(val forGood: Boolean) : PlayEvent
    data object FocusGained : PlayEvent
    data object Seek : PlayEvent
    data object Ended : PlayEvent
    data object Failed : PlayEvent
    /** Frees the decoder and keeps the file. */
    data object Suspend : PlayEvent
    data object Stop : PlayEvent
}

/** [wantsPlay] is what the play button shows; sound and picture move only when also [playing]. */
data class PlayModel(
    val phase: Phase = Phase.NONE,
    val wantsPlay: Boolean = false,
    val resumeOnFocus: Boolean = false,
) {
    val playing get() = phase == Phase.READY && wantsPlay

    fun on(event: PlayEvent): PlayModel = when (event) {
        is PlayEvent.Open -> PlayModel(Phase.LOADING, event.play)
        PlayEvent.Wait -> PlayModel(Phase.UNLOADED)
        PlayEvent.Stop -> PlayModel()
        PlayEvent.Prepared -> if (phase == Phase.LOADING) copy(phase = Phase.READY) else this
        PlayEvent.Play -> when (phase) {
            Phase.UNLOADED -> PlayModel(Phase.LOADING, true)
            Phase.LOADING, Phase.READY, Phase.ENDED ->
                PlayModel(if (phase == Phase.ENDED) Phase.READY else phase, true)
            Phase.NONE, Phase.FAILED -> this
        }
        PlayEvent.Pause -> copy(wantsPlay = false, resumeOnFocus = false)
        is PlayEvent.FocusLost -> copy(wantsPlay = false,
            resumeOnFocus = !event.forGood && (wantsPlay || resumeOnFocus))
        PlayEvent.FocusGained -> if (resumeOnFocus) copy(wantsPlay = true, resumeOnFocus = false) else this
        PlayEvent.Seek -> if (phase == Phase.ENDED) copy(phase = Phase.READY) else this
        PlayEvent.Ended -> if (phase == Phase.READY) PlayModel(Phase.ENDED) else this
        PlayEvent.Failed -> if (phase.holdsDecoder) PlayModel(Phase.FAILED) else this
        PlayEvent.Suspend -> if (phase.holdsDecoder) PlayModel(Phase.UNLOADED) else this
    }
}
