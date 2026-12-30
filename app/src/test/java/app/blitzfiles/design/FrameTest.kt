package app.blitzfiles.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun floatingBarSlantsAreParallel() {
        for (height in listOf(56f, 80f, 130f)) {
            for (y in listOf(0f, height / 3, height)) {
                // What the two sides take away adds up to the same at every depth.
                assertEquals(height * Style.TAN, Frame.leftIn(y, height) + Frame.rightIn(y), 0.001f)
            }
            assertEquals(0f, Frame.leftIn(height, height), 0f)
            assertEquals(0f, Frame.rightIn(0f), 0f)
        }
    }

    /**
     * A message's buttons at densities 2 to 3.5: one, two side by side, two stacked, under one
     * or two lines of words, at normal text and at 1.3.
     */
    @Test
    fun messageButtonsKeepClearOfTheRightSlant() {
        for (density in listOf(2f, 2.625f, 3.5f)) for (scale in listOf(1f, 1.3f)) {
            fun dp(value: Int) = (value * density).toInt()
            val high = maxOf(dp(48), (15 * scale * density * 1.4f).toInt())
            val line = (13 * scale * density * 1.4f).toInt()
            for (lines in 1..2) for (stacked in 1..2) for (under in listOf(false, true)) {
                val buttons = high * stacked
                val words = line * lines + dp(8)
                val bar = if (under) dp(12) + words + buttons else maxOf(dp(56), words, buttons)
                val end = Frame.buttonEnd(bar, buttons, high, under, dp(4), dp(8))
                val top = if (under) bar - buttons else (bar - buttons) / 2
                for (i in 0 until stacked) {
                    // The top right corner of this button's fill, which leans as the bar does.
                    val corner = (top + i * high + dp(4)).toFloat()
                    assertTrue(end >= Frame.rightIn(corner).toInt())
                }
            }
        }
    }
}
