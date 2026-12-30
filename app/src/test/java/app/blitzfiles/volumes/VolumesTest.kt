package app.blitzfiles.volumes

import app.blitzfiles.NativeVolumes
import app.blitzfiles.ops.fitsDrive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VolumesTest {
    private fun rust(path: String) = File("../native/$path").readText()

    @Test
    fun namesADriveCannotKeep() {
        for (name in listOf("a.txt", "Trip to Goa (2)", "नोट.pdf", ".hidden")) assertTrue(name, fitsDrive(name))
        for (name in listOf("a?", "a:b", "a*", "\"a\"", "a<b", "a>b", "a\\b", "a|b", "a\nb", "a.", "a ")) {
            assertFalse(name, fitsDrive(name))
        }
    }

    @Test
    fun kotlinAndRustAgree() {
        assertTrue("const FAT32: u8 = ${NativeVolumes.FAT32};" in rust("src/volumes.rs"))
        // The engine's rule for names, which fitsDrive mirrors.
        assertTrue("""b"\"*:<>?\\|".contains(b)""" in rust("ops/src/lib.rs"))
    }

    @Test
    fun aMoveThatKeptTheOriginalHasTheSameCodeBothSides() {
        val code = app.blitzfiles.ops.SkipReason.KEPT.ordinal
        assertEquals(true, "SkipReason::Kept => $code," in rust("src/ops.rs"))
    }
}
