package app.blitzfiles.browse

import org.junit.Assert.assertEquals
import org.junit.Test

class BlockedTest {
    private fun blocked(path: String) =
        blockedByAndroid(path.toByteArray(), "/storage/emulated/0".toByteArray())

    @Test
    fun androidDataAndObbAndWhatIsInThem() {
        assertEquals(listOf(true, true, true, true, false, false, false, false), listOf(
            "Android/data", "Android/obb", "Android/data/app.example/files", "android/OBB",
            "Android", "Android/media", "Android/database", "Download/Android/data",
        ).map { blocked("/storage/emulated/0/$it") })
    }
}
