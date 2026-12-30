package app.blitzfiles.design

import org.junit.Assert.assertEquals
import org.junit.Test

/** The equal parts of segments and buttons, on a row 320 wide. */
class FrameTest {
    /** Each part's left and right edge at the top and the bottom, on the row. */
    private fun edges(count: Int) = (0 until count).map { i ->
        val x = 320f * i / count
        val shape = Frame.partShape(i, count, 320f / count, 48f, 4f)
        FloatArray(4) { x + shape[it] }
    }

    @Test
    fun outerEdgesAreStraightAndInnerOnesParallelFourApart() {
        for (count in 2..4) {
            val parts = edges(count)
            assertEquals(0f, parts.first()[0], 0.01f)
            assertEquals(0f, parts.first()[3], 0.01f)
            assertEquals(320f, parts.last()[1], 0.01f)
            assertEquals(320f, parts.last()[2], 0.01f)
            for ((left, right) in parts.zipWithNext()) {
                assertEquals(4f, right[0] - left[1], 0.01f)
                assertEquals(4f, right[3] - left[2], 0.01f)
                assertEquals(48f * Style.TAN, left[1] - left[2], 0.01f)
            }
        }
    }

    /** The drawing's numbers for two parts: the first from 0, the second's box from 156. */
    @Test
    fun matchesTheDrawing() {
        val (first, second) = edges(2)
        val lean = 48f * Style.TAN / 2
        assertEquals(158f + lean, first[1], 0.01f)
        assertEquals(162f - lean, second[3], 0.01f)
    }
}
