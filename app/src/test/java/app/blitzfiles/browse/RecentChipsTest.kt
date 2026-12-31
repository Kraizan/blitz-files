package app.blitzfiles.browse

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentChipsTest {
    @Test
    fun aChipOfAKindTakesThatKindsColour() {
        for ((_, label, kind) in RECENT_CHIPS) if (kind != null) assertEquals(kind.label, label)
        // All and Downloads are of no one kind.
        assertEquals(listOf(true, true, false, false, false), RECENT_CHIPS.map { it.third == null })
    }
}
