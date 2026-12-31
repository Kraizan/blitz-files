package app.blitzfiles.collections

import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import org.junit.Assert.assertEquals
import org.junit.Test

class RelocateTest {
    /** What is on a made-up storage: each path's size and time. */
    private val files = LinkedHashMap<String, Pair<Long, Long>>()
    private var searches = 0

    private fun missing(path: String, size: Long, time: Long, folder: Boolean = false) =
        Member(path.toByteArray(), folder, size, time, 0, present = false)

    private fun find(vararg members: Member, most: Int = 100) = findMoved(members.toList(), most,
        { name ->
            searches++
            files.keys.map { it.toByteArray() }.filter { nameIn(it).contentEquals(name) }
        },
        { paths ->
            LongArray(paths.size * 2) { i ->
                val file = files[String(paths[i / 2])]
                if (i % 2 == 0) file?.first ?: -1 else file?.second ?: -1
            }
        }).entries.associate { (key, path) -> key to String(path) }

    private fun key(path: String) = keyOf(path.toByteArray())

    @Test
    fun nameSizeAndTimeMustAllMatch() {
        files["/s/a/x.pdf"] = 10L to 1L
        files["/s/b/x.pdf"] = 11L to 2L
        files["/s/c/x.pdf"] = 10L to 2L
        files["/s/.blitz-recycle-bin/x.pdf"] = 10L to 3L
        assertEquals(mapOf(key("/s/old/x.pdf") to "/s/c/x.pdf"),
            find(missing("/s/old/x.pdf", 10, 2)))
        assertEquals(emptyMap<String, String>(), find(missing("/s/old/x.pdf", 10, 3)))
    }

    @Test
    fun aFolderMovedCostsOneSearch() {
        for (i in 1..50) files["/s/new/$i.jpg"] = i.toLong() to i.toLong()
        val found = find(*(1..50).map { missing("/s/old/$it.jpg", it.toLong(), it.toLong()) }
            .toTypedArray())
        assertEquals(50, found.size)
        assertEquals("/s/new/7.jpg", found[key("/s/old/7.jpg")])
        assertEquals(1, searches)
    }

    @Test
    fun theSearchesAreLimitedAndFoldersAreNotLookedFor() {
        files["/s/new/d"] = 1L to 1L
        val found = find(missing("/s/old/d", 1, 1, folder = true), missing("/s/o/1", 1, 1),
            missing("/s/o/2", 2, 2), missing("/s/o/3", 3, 3), most = 2)
        assertEquals(emptyMap<String, String>(), found)
        assertEquals(2, searches)
    }
}
