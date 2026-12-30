package app.blitzfiles.view.media

import app.blitzfiles.view.audio.MOST_UNPLAYABLE
import app.blitzfiles.view.audio.nextSpeed
import app.blitzfiles.view.audio.skipsOn
import app.blitzfiles.view.audio.speedLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTest {
    @Test fun speedsGoRound() {
        assertEquals(1.25f, nextSpeed(1f))
        assertEquals(0.75f, nextSpeed(2f))
        assertEquals("1\u00d7", speedLabel(1f))
        assertEquals("1.25\u00d7", speedLabel(1.25f))
    }

    @Test fun threeUnplayableInARowThenItStops() {
        assertTrue(skipsOn(1, true))
        assertTrue(skipsOn(MOST_UNPLAYABLE, true))
        assertFalse(skipsOn(MOST_UNPLAYABLE + 1, true))
        assertFalse(skipsOn(1, false))
    }

    private fun after(vararg events: PlayEvent) = events.fold(PlayModel()) { m, e -> m.on(e) }
    private val playing = arrayOf<PlayEvent>(PlayEvent.Open(true), PlayEvent.Prepared)

    @Test fun openPrepareEnd() {
        assertTrue(after(*playing).playing)
        val ended = after(*playing, PlayEvent.Ended)
        assertEquals(Phase.ENDED, ended.phase)
        assertFalse(ended.wantsPlay)
        assertTrue(ended.on(PlayEvent.Play).playing)
        assertEquals(Phase.READY, ended.on(PlayEvent.Seek).phase)
    }

    @Test fun pauseWhileLoadingHolds() {
        val model = after(PlayEvent.Open(true), PlayEvent.Pause, PlayEvent.Prepared)
        assertFalse(model.playing)
        assertEquals(Phase.READY, model.phase)
    }

    @Test fun soundComesBackOnlyAfterAShortLoss() {
        val brief = after(*playing, PlayEvent.FocusLost(false))
        assertFalse(brief.playing)
        assertTrue(brief.on(PlayEvent.FocusGained).playing)
        assertFalse(after(*playing, PlayEvent.FocusLost(true), PlayEvent.FocusGained).playing)
        // Paused by hand meanwhile stays paused.
        assertFalse(brief.on(PlayEvent.Pause).on(PlayEvent.FocusGained).playing)
    }

    @Test fun suspendFreesTheDecoderAndPlayLoadsAgain() {
        val left = after(*playing, PlayEvent.Suspend)
        assertFalse(left.phase.holdsDecoder)
        assertEquals(Phase.LOADING, left.on(PlayEvent.Play).phase)
    }

    @Test fun lateNewsIsIgnored() {
        assertEquals(PlayModel(), after(PlayEvent.Prepared, PlayEvent.Ended, PlayEvent.Failed))
        val failed = after(PlayEvent.Open(true), PlayEvent.Failed, PlayEvent.Play)
        assertEquals(Phase.FAILED, failed.phase)
    }

    @Test fun clockAndSeek() {
        assertEquals("0:00", clock(-5))
        assertEquals("3:07", clock(187_900))
        assertEquals("1:02:03", clock(3_723_000))
        assertEquals(500, seekAt(60f, 10f, 110f, 1000))
        assertEquals(1000, seekAt(900f, 10f, 110f, 1000))
        assertEquals(0, seekAt(5f, 10f, 10f, 1000))
        assertEquals(0f, played(5, 0))
        assertEquals(0, skipped(3000, -10_000, 60_000))
        assertEquals(60_000, skipped(55_000, 10_000, 60_000))
        assertEquals(65_000, skipped(55_000, 10_000, 0))
        assertEquals(-1, third(10f, 300))
        assertEquals(0, third(150f, 300))
        assertEquals(1, third(290f, 300))
    }

    @Test fun thePictureKeepsItsShape() {
        assertEquals(1000 to 562, fitted(1000, 2000, 1920, 1080))
        assertEquals(1000 to 2000, fitted(1000, 2000, 1000, 1999))
        assertEquals(10 to 20, fitted(10, 20, 0, 0))
    }

    @Test fun oneSeekAtATimeTheLastWins() {
        val gate = SeekGate()
        assertEquals(SeekTo(1, false), gate.request(SeekTo(1, false)))
        assertNull(gate.request(SeekTo(2, false)))
        assertNull(gate.request(SeekTo(3, true)))
        assertEquals(SeekTo(3, true), gate.done())
        assertNull(gate.done())
        assertFalse(gate.busy)
    }
}
