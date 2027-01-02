package app.blitzfiles.collections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionTest {
    private fun file(path: String) = Doomed(path.toByteArray(), false)
    private fun folder(path: String) = Doomed(path.toByteArray(), true)
    private fun paths(found: Deletion) = found.files.map { String(it.path) }

    @Test
    fun aFileInTwoCollectionsGoesOnce() {
        val found = deletion(listOf(file("/s/a"), file("/s/b"), file("/s/a")), emptyList())
        assertEquals(listOf("/s/a", "/s/b"), paths(found))
        assertEquals(0, found.searched)
    }

    @Test
    fun whatIsInsideAFolderThatGoesIsNotDeletedByItself() {
        val found = deletion(listOf(file("/s/dir/sub/a"), folder("/s/dir"), file("/s/dirt/b")),
            listOf(listOf(folder("/s/dir/sub"))))
        assertEquals(listOf("/s/dir", "/s/dirt/b"), paths(found))
        assertEquals(0, found.searched)
    }

    @Test
    fun aSavedSearchesMatchesAreCounted() {
        val found = deletion(listOf(file("/s/a")), listOf(listOf(file("/s/a"), file("/s/b"))))
        assertEquals(listOf("/s/a", "/s/b"), paths(found))
        assertEquals(2, found.searched)
    }

    @Test
    fun aSearchThatCannotBeRunLeavesEveryFile() {
        val found = deletion(listOf(file("/s/a")), listOf(null))
        assertTrue(found.unlisted)
        assertTrue(found.files.isEmpty())
    }

    @Test
    fun filesThatAnotherCollectionHasAreCounted() {
        val doomed = listOf(file("/s/a"), file("/s/b"), folder("/s/dir"), file("/s/kept/c"),
            folder("/s/other"))
        val found = deletion(doomed, emptyList()) {
            listOf(file("/s/a"), file("/s/dir/deep/x"), folder("/s/kept"), file("/s/otherwise"))
        }
        assertEquals(3, found.shared)
        assertEquals(0, deletion(doomed, emptyList()).shared)
        deletion(emptyList(), emptyList()) { error("nothing to go, nothing to ask") }
    }

    @Test
    fun deletingSeveralCollectionsIsUndoneInPlace() {
        val list = CollectionList()
        for (id in listOf("d", "c", "b", "a")) list.create(id, id, 0)
        val deleted = list.delete(listOf("c", "a", "gone", "d"))
        assertEquals(listOf("b"), list.all.map { it.id })
        list.restore(deleted)
        assertEquals(listOf("a", "b", "c", "d"), list.all.map { it.id })
    }
}
