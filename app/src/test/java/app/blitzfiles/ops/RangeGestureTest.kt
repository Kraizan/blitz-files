package app.blitzfiles.ops

import org.junit.Assert.assertEquals
import org.junit.Test

class RangeGestureTest {
    private val list = mutableListOf("a", "b", "c", "d", "e", "f")
    private val selected = LinkedHashSet<String>()
    private val gesture = RangeGesture(10f)

    /** A long press on [key] with the finger at 100, 100. */
    private fun press(key: String) {
        selected.add(key)
        gesture.begin(key, list.indexOf(key), 100f, 100f)
    }

    /** The finger is at [y], over [under]. */
    private fun finger(y: Float, under: String) {
        if (!gesture.move(100f, y)) return
        gesture.reach(list.indexOf(under), list.size, list::get, { list[it] in selected },
            { selected.add(list[it]) }, { selected.remove(it) })
    }

    @Test fun aStillFingerSelectsOneThoughTheListMoves() {
        press("b")
        // The keyboard closes: other rows pass under the finger, which only jitters.
        finger(100f, "d")
        finger(104f, "e")
        finger(91f, "f")
        assertEquals(setOf("b"), selected)
    }

    @Test fun aFingerPastTheSlopSelectsARange() {
        press("b")
        finger(150f, "d")
        assertEquals(setOf("b", "c", "d"), selected)
        finger(120f, "c")
        assertEquals(setOf("b", "c"), selected)
        finger(60f, "a")
        assertEquals(setOf("a", "b"), selected)
        // Back near the start still follows: it was a drag.
        finger(100f, "b")
        assertEquals(setOf("b"), selected)
    }

    @Test fun whatWasSelectedBeforeStaysWhenTheRangeDrawsBack() {
        selected.add("d")
        press("b")
        finger(150f, "e")
        finger(110f, "b")
        assertEquals(setOf("b", "d"), selected)
    }

    @Test fun anUpdateDuringThePressKeepsTheSameFile() {
        val at = list.indexOf("c")
        list.add(0, "new")
        assertEquals(3, positionOf("c", at, list.size, list::get))
        list.remove("c")
        assertEquals(-1, positionOf("c", at, list.size, list::get))
    }

    @Test fun theAnchorIsTheFileNotThePosition() {
        press("c")
        list.add(0, "new")
        list.add(1, "newer")
        finger(150f, "d")
        assertEquals(setOf("c", "d"), selected)
    }

    @Test fun aVanishedAnchorSelectsNothingMore() {
        press("c")
        list.remove("c")
        finger(150f, "e")
        assertEquals(setOf("c"), selected)
    }
}
