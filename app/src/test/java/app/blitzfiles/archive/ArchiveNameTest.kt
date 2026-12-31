package app.blitzfiles.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveNameTest {
    @Test
    fun onlyNamesEndingInAnArchivesEnding() {
        for (name in listOf("/a/b.zip", "/a/B.ZIP", "/a/b.rar", "/a/b.7Z", "/a/b.part2.rar")) {
            assertTrue(name, isArchiveName(name.toByteArray()))
        }
        for (name in listOf("/a/b.zipx", "/a/zip", ".zip", "/a.zip/b", "/a/b.tar", "/a/b.r00", "7z")) {
            assertFalse(name, isArchiveName(name.toByteArray()))
        }
    }

    @Test
    fun theFirstPartOfALaterOne() {
        fun first(name: String) = firstPart(name.toByteArray())?.let(::String)
        assertEquals("/a/b.part1.rar", first("/a/b.part3.rar"))
        assertEquals("/a/b.part001.rar", first("/a/b.part010.rar"))
        assertEquals("/a/b.PART01.RAR", first("/a/b.PART02.RAR"))
        for (name in listOf("/a/b.part1.rar", "/a/b.part001.rar", "/a/b.rar", "/a/part2.rar")) {
            assertNull(name, first(name))
        }
    }
}
