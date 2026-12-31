package app.blitzfiles.ops

import app.blitzfiles.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether a result is announced, and what the notification then says. */
class NoticeTest {
    private val words = Words()

    private fun notice(finished: Finished) =
        words.notice(finished, words.report(finished), "Backup")

    @Test
    fun onlyALongOneThatEndsOutOfSight() {
        val long = listOf(OpKind.COPY, OpKind.MOVE, OpKind.EXTRACT, OpKind.COMPRESS)
        for (kind in OpKind.entries) {
            assertEquals(kind.name, kind in long, announces(kind, true, false, false))
            assertFalse(announces(kind, false, false, false))
            assertFalse(announces(kind, true, true, false))
            assertFalse(announces(kind, true, false, true))
        }
    }

    @Test
    fun successSaysWhereTo() {
        val notice = notice(finished(OpKind.COPY, *Array(12) { done() }))
        assertEquals("12 files copied to Backup", notice.title)
        assertNull(notice.text)
        assertFalse("Backup" in notice.publicTitle)
    }

    @Test
    fun someFailedGiveTheCountAndAFullDiskFirst() {
        val outcomes = Array<Outcome>(12) { done() }
        outcomes[0] = Outcome.Failed(13)
        outcomes[1] = Outcome.Failed(13)
        outcomes[2] = Outcome.Failed(28)
        val notice = notice(finished(OpKind.COPY, *outcomes))
        assertEquals("3 of 12 files failed", notice.title)
        assertEquals("Not enough space. Free some space, then try again.", notice.text)
        assertFalse("12" in notice.publicTitle)
    }

    @Test
    fun aMergedFolderGivesItsReason() {
        val skipped = listOf(SkippedEntry("/s/from/f0/a".toByteArray(), SkipReason.FAILED, 28))
        val notice = notice(finished(OpKind.MOVE,
            Outcome.Partial("/s/Backup/f0".toByteArray(), skipped), done(),
            conflict = Conflict.MERGE_REPLACE, folders = listOf(true, true)))
        assertEquals("1 of 2 folders failed", notice.title)
        assertTrue(notice.text!!.startsWith("Not enough space"))
    }

    @Test
    fun whatWasChosenToBeSkippedIsNoFailure() {
        val notice = notice(finished(OpKind.COPY, done(), Outcome.Skipped(SkipReason.EXISTS)))
        assertEquals("1 file copied. 1 skipped", notice.title)
    }

    @Test
    fun oneItemSaysWhatDidNotHappen() {
        val notice = notice(finished(OpKind.COPY, Outcome.Failed(28)))
        assertEquals("Nothing was copied. 1 failed", notice.title)
        assertEquals("Not enough space. Free some space, then try again.", notice.text)
    }

    @Test
    fun androidStoppingItIsTheReason() {
        val notice = notice(finished(OpKind.COPY, done(), Outcome.Skipped(SkipReason.CANCELLED),
            stop = Stop.TIME_LIMIT))
        assertEquals("1 of 2 files failed", notice.title)
        assertEquals(words.getString(R.string.stopped_time), notice.text)
    }

    @Test
    fun aMergeThatSkippedWhatItWasToldToSucceeded() {
        val skipped = List(3) { SkippedEntry("/s/from/f0/$it".toByteArray(), SkipReason.EXISTS) }
        val report = words.report(finished(OpKind.MOVE,
            Outcome.Partial("/s/Backup/f0".toByteArray(), skipped),
            conflict = Conflict.MERGE_SKIP, folders = listOf(true)))
        assertEquals("1 folder moved. 3 with taken names left where they were", report.headline)
        assertTrue(report.success)
    }

    @Test
    fun failedEntriesAndPutBackHaveTheirOwnWords() {
        val entry = SkippedEntry("/s/from/f0/a".toByteArray(), SkipReason.FAILED, 28)
        val merged = words.report(finished(OpKind.COPY,
            Outcome.Partial("/s/Backup/f0".toByteArray(), listOf(entry)),
            conflict = Conflict.MERGE_REPLACE, folders = listOf(true)))
        assertTrue(merged.problems.any { it.startsWith("a: not enough space") })

        val back = words.report(finished(OpKind.PUT_BACK, done(),
            Outcome.Skipped(SkipReason.CHANGED), Outcome.Skipped(SkipReason.EXISTS),
            Outcome.Failed(ENOENT)))
        assertEquals("1 file moved back. 3 couldn’t be put back", back.headline)
        assertEquals(listOf("f1: left where it is: it has changed since it was moved.",
            "f2: left where it is: its old name is taken again.",
            "f3: not found: it, or the folder it was in, is no longer there."), back.problems)
    }
}
