package app.blitzfiles.documents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduleTest {
    @Test
    fun readingGoesOnAfterARestOrAfterQuiet() {
        assertEquals(DocumentLimits.REST_MS, nextSlice(Indexer.Left.MORE, cut = false))
        assertEquals(DocumentLimits.QUIET_MS, nextSlice(Indexer.Left.MORE, cut = true))
    }

    @Test
    fun nothingIsTriedAgainWhenNothingIsLeftOrNothingCanBeWritten() {
        for (cut in listOf(false, true)) {
            assertNull(nextSlice(Indexer.Left.NOTHING, cut))
            assertNull(nextSlice(Indexer.Left.STUCK, cut))
        }
    }
}
