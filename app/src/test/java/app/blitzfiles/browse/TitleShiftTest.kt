package app.blitzfiles.browse

import org.junit.Assert.assertEquals
import org.junit.Test

class TitleShiftTest {
    @Test
    fun everyTitleEndsOnTheSameBaseline() {
        // A full face, a smaller one that bottom gravity leaves low, and a view made taller.
        for ((height, laid) in listOf(100 to 76, 100 to 81, 130 to 111)) {
            assertEquals(height - 24, laid + titleShift(height, 24, laid))
        }
    }
}
