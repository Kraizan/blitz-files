package app.blitzfiles.external

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    private fun clean(raw: String?, extension: String? = null) = cleanName(raw, extension, "File")

    @Test
    fun aNameIsNeverAPath() {
        assertEquals("passwd", clean("../../etc/passwd"))
        assertEquals("b.txt", clean("a\\b.txt"))
        assertEquals("a", clean("a/"))
        assertEquals("File", clean(".."))
        assertEquals("File", clean("/"))
        assertEquals("File", clean(null))
        assertEquals("hidden", clean(".hidden"))
    }

    @Test
    fun controlAndReorderingCharactersGo() {
        assertEquals("ab.txt", clean("a\u0000\n\tb.txt"))
        assertEquals("gpj.apk", clean("\u202Egpj.apk"))
        assertEquals("a_b_.txt", clean("a:b?.txt"))
        assertEquals("a_", clean("a\uD800"))
        assertEquals("\uD83D\uDE00.png", clean("\uD83D\uDE00.png"))
        assertEquals("name", clean("  name.  "))
    }

    @Test
    fun anEndingIsAddedOnlyWhereThereIsNone() {
        assertEquals("photo.jpg", clean("photo", "jpg"))
        assertEquals("photo.png", clean("photo.png", "jpg"))
        assertEquals("File.pdf", clean("", "pdf"))
        assertEquals("a", clean("a", "../x"))
    }

    @Test
    fun longNamesAreCutBetweenCharactersKeepingTheEnding() {
        val name = clean("\u00e9".repeat(300) + ".jpeg")
        assertTrue(name.endsWith(".jpeg"))
        assertTrue(name.toByteArray().size <= 247)
        assertTrue(numbered(name, 999).toByteArray().size <= 255)
        assertTrue(clean("x".repeat(500)).length == 247)
    }

    @Test
    fun laterFormsAreNumberedBeforeTheEnding() {
        assertEquals("a.txt", numbered("a.txt", 1))
        assertEquals("a (2).txt", numbered("a.txt", 2))
        assertEquals("notes (3)", numbered("notes", 3))
        assertEquals("v1. final (2)", numbered("v1. final", 2))
    }

    @Test
    fun aTakenNameIsKeptAndTheNewFileNumbered() {
        val folder = Files.createTempDirectory("save").toFile()
        try {
            File(folder, "a.txt").writeText("old")
            File(folder, "a (2).txt").mkdir()
            val part = File(folder, ".part").apply { writeText("new") }
            val placed = place(part, folder, "a.txt")
            assertEquals("a (3).txt", placed.name)
            assertEquals("new", placed.readText())
            assertEquals("old", File(folder, "a.txt").readText())
            assertTrue(!part.exists())
        } finally {
            folder.deleteRecursively()
        }
    }
}
