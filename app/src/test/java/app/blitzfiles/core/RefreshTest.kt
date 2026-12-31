package app.blitzfiles.core

import org.junit.Assert.assertEquals
import org.junit.Test

class RefreshTest {
    @Test
    fun aWalkWaitsOutTheInterval() {
        assertEquals(0, refreshWait(null, 100))
        assertEquals(20_000, refreshWait(1_000, 11_000))
        assertEquals(0, refreshWait(1_000, 100_000))
        assertEquals(50_000, refreshWait(1_000, 11_000, 60_000))
    }

    @Test
    fun walksSpreadOutWhileChangesKeepComing() {
        var interval = refreshInterval(30_000, null)
        assertEquals(30_000, interval)
        val seen = List(5) {
            interval = refreshInterval(interval, interval)
            interval
        }
        assertEquals(listOf(60_000L, 120_000L, 240_000L, 300_000L, 300_000L), seen)
        // Quiet for long enough: soon again.
        assertEquals(30_000, refreshInterval(interval, 11 * 60_000L))
    }
}
