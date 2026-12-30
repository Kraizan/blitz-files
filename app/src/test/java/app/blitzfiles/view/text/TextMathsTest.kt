package app.blitzfiles.view.text

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class TextMathsTest {
    @Test fun sizesGoInStepsBetweenTheLimits() {
        assertEquals(17.5f, textSizeFor(14f, 1.24f))
        assertEquals(TEXT_SIZE_MIN, textSizeFor(14f, 0.1f))
        assertEquals(TEXT_SIZE_MAX, textSizeFor(14f, 9f))
    }

    @Test fun theHandleAndTheRowAgree() {
        assertEquals(0f, thumbAt(5, 10, 20))
        assertEquals(1f, thumbAt(990, 1000, 10))
        assertEquals(495, rowFor(0.5f, 1000, 10))
        assertEquals(999, rowFor(1f, 1000, 10))
        assertEquals(0.25f, thumbAtOffset(25, 100))
        assertEquals(100, offsetFor(2f, 100))
        assertEquals(3, gutterDigits(7))
        assertEquals(7, gutterDigits(1_000_000))
    }

    private fun packed(vararg rows: Triple<Long, Boolean, List<String>>): ByteArray {
        val out = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(rows.size)
        for ((line, continued, cells) in rows) {
            out.putLong(line * 10).putLong(line).put(if (continued) 1 else 0).putInt(cells.size)
            for (cell in cells) {
                val bytes = cell.toByteArray()
                out.putInt(bytes.size).put(bytes)
            }
        }
        return out.array().copyOf(out.position())
    }

    @Test fun rowsAreReadAndJoined() {
        val rows = decodeRows(packed(Triple(0, false, listOf("héllo ")),
            Triple(0, true, listOf("world")), Triple(1, false, listOf("next", "cell"))))
        assertEquals(listOf("next", "cell"), rows[2].cells)
        assertEquals(20 / 2L, rows[2].offset)
        // A cut line is one line again.
        assertEquals("llo world\nne", joinRows(rows, 2, 2, 1000))
        assertEquals("llo w", joinRows(rows, 2, 2, 5))
    }
}
