package app.blitzfiles.search

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OriginTest {
    @Test fun onlyTheHost() {
        assertEquals("hdfcbank.com",
            Origin.host("https://user:pw@WWW.HDFCBank.com:443/s/x.pdf?token=1#a"))
        assertEquals("cdn.example.net", Origin.host("blob:https://cdn.example.net/1f2e"))
        assertEquals("example.com", Origin.host("http://example.com?x=/y"))
        assertEquals("[2001:db8::1]", Origin.host("https://[2001:db8::1]:8080/a"))
        for (other in listOf(null, "", "data:text/plain,x", "content://media/1", "file:///a/b",
            "android-app://com.example/x", "https://", "example.com/a")) {
            assertNull(other, Origin.host(other))
        }
    }

    @Test fun pageFirstThenFileThenApp() {
        assertEquals(listOf("bank.example", "cdn.example", "Chrome"),
            Origin.of("https://bank.example/a", "https://cdn.example/f", "Chrome")!!.parts)
        assertEquals(listOf("a.example"),
            Origin.of("https://a.example/", "https://a.example/f", null)!!.parts)
        assertNull(Origin.of(null, "data:x", null))
    }

    @Test fun cacheKeepsIt() {
        val origins = mapOf("/s/Download/a.pdf" to Origin(listOf("bank.example", "Chrome")),
            "/s/Download/\u00e9.pdf" to Origin(listOf("x.example")))
        val out = ByteArrayOutputStream()
        Origin.write(origins, out)
        val read = Origin.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(origins.mapValues { it.value.parts }, read.mapValues { it.value.parts })
    }

    @Test(expected = Exception::class) fun cutCacheIsRefused() {
        val out = ByteArrayOutputStream()
        Origin.write(mapOf("/s/a" to Origin(listOf("x.example"))), out)
        Origin.read(ByteArrayInputStream(out.toByteArray().copyOf(out.size() - 3)))
    }
}
