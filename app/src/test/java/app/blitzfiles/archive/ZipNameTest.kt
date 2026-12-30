package app.blitzfiles.archive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZipNameTest {
    @Test
    fun onlyNamesEndingInZip() {
        for (name in listOf("/a/b.zip", "/a/B.ZIP")) assertTrue(name, isZipName(name.toByteArray()))
        for (name in listOf("/a/b.zipx", "/a/zip", ".zip", "/a.zip/b")) {
            assertFalse(name, isZipName(name.toByteArray()))
        }
    }
}
