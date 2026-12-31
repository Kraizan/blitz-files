package app.blitzfiles.ops

import org.junit.Assert.assertEquals
import org.junit.Test

/** When a move or rename offers Undo, and for which items. */
class UndoTest {
    private val stamp = byteArrayOf(1)

    @Test
    fun onlyWhereItCanBeExact() {
        for (conflict in Conflict.entries) {
            val plain = conflict == Conflict.SKIP || conflict == Conflict.KEEP_BOTH
            assertEquals(conflict.name, plain, canPutBack(OpKind.MOVE, conflict, false))
            assertEquals(false, canPutBack(OpKind.MOVE, conflict, true))
        }
        assertEquals(true, canPutBack(OpKind.RENAME, Conflict.SKIP, false))
        assertEquals(false, canPutBack(OpKind.COPY, Conflict.SKIP, false))
        assertEquals(false, canPutBack(OpKind.PUT_BACK, Conflict.SKIP, false))
    }

    @Test
    fun onlyWhatMovedAndIsKnownAgain() {
        val moved = finished(OpKind.MOVE, done(), Outcome.Skipped(SkipReason.EXISTS), done(),
            done(), stamps = listOf(stamp, stamp, ByteArray(0), stamp))
        assertEquals(listOf(0, 3), moved.undoable)
        assertEquals(emptyList<Int>(), finished(OpKind.MOVE, done()).undoable)
        assertEquals(emptyList<Int>(), finished(OpKind.COPY, done()).undoable)
        assertEquals(listOf(0), finished(OpKind.TRASH, done()).undoable)
    }
}
