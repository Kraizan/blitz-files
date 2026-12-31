package app.blitzfiles.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {
    /** Holds a turn of [priority] on a thread of its own until [end]. */
    private class Held(priority: Priority) {
        private val started = CountDownLatch(1)
        private val over = CountDownLatch(1)
        private val worker = thread {
            Turns.take(priority) {
                started.countDown()
                over.await()
            }
        }

        init {
            assertTrue(started.await(5, TimeUnit.SECONDS))
        }

        fun end() {
            over.countDown()
            worker.join()
        }
    }

    private fun starts(latch: CountDownLatch) = latch.await(5, TimeUnit.SECONDS)
    private fun waits(latch: CountDownLatch) = !latch.await(100, TimeUnit.MILLISECONDS)

    private fun ask(
        priority: Priority, cancel: Cancel? = null, hurry: () -> Boolean = { false },
        done: (Unit?) -> Unit = {},
    ): CountDownLatch {
        val ran = CountDownLatch(1)
        thread {
            done(Turns.take(priority, cancel, hurry) { ran.countDown() })
        }
        return ran
    }

    @Test
    fun lowerWorkWaitsForHigherAndThenRuns() {
        val copy = Held(Priority.COPY)
        val reading = ask(Priority.READING)
        assertTrue(waits(reading))
        copy.end()
        assertTrue(starts(reading))
    }

    @Test
    fun higherWorkAndWhatTheUserWaitsForGoAtOnce() {
        val reading = Held(Priority.READING)
        assertTrue(starts(ask(Priority.REFRESH)))
        val copy = Held(Priority.COPY)
        assertTrue(starts(ask(Priority.FOLDER_SIZES)))
        copy.end()
        reading.end()
    }

    @Test
    fun hurriedWorkDoesNotWait() {
        val copy = Held(Priority.COPY)
        var searching = false
        val walk = ask(Priority.REFRESH, hurry = { searching })
        assertTrue(waits(walk))
        searching = true
        Turns.wake()
        assertTrue(starts(walk))
        copy.end()
    }

    @Test
    fun cancelledWorkLeavesItsPlaceAndIsNotRun() {
        val copy = Held(Priority.COPY)
        val cancel = Cancel()
        val left = CountDownLatch(1)
        var answer: Unit? = Unit
        val ran = ask(Priority.PHOTOS, cancel) {
            answer = it
            left.countDown()
        }
        assertTrue(waits(ran))
        cancel.cancel()
        assertTrue(starts(left))
        assertNull(answer)
        assertFalse(ran.count == 0L)
        copy.end()
        // It holds up nothing lower.
        assertEquals(1, Turns.take(Priority.GROUPING) { 1 })
    }
}
