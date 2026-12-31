package app.blitzfiles.external

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SEND = "android.intent.action.SEND"
private const val MANY = "android.intent.action.SEND_MULTIPLE"
private const val GET = "android.intent.action.GET_CONTENT"
private const val VIEW = "android.intent.action.VIEW"

class IntentsTest {
    private fun ask(
        action: String?, type: String? = null, data: String? = null,
        streams: List<String> = emptyList(), mimeTypes: List<String>? = null,
        multiple: Boolean = false,
    ) = classify(action, type, data, streams, mimeTypes, multiple)

    @Test
    fun sharedFilesAreSaved() {
        val one = ask(SEND, "image/png", streams = listOf("content://a/1")) as Request.Save
        assertEquals(listOf("content://a/1"), one.uris)
        val two = ask(MANY, streams = listOf("content://a/1", "file:///storage/x")) as Request.Save
        assertEquals(2, two.uris.size)
    }

    @Test
    fun sharingWithoutAFileOrWithAnOddOneIsRefused() {
        assertTrue(ask(SEND, "text/plain") is Request.Refused)
        for (odd in listOf("http://a/b", "file://host/b", "android.resource://a/1", "/data/x", "")) {
            assertTrue(odd, ask(MANY, streams = listOf("content://a/1", odd)) is Request.Refused)
        }
    }

    @Test
    fun tooManyFilesAreRefused() {
        val most = List(MOST_ITEMS) { "content://a/$it" }
        assertTrue(ask(MANY, streams = most) is Request.Save)
        val over = ask(MANY, streams = most + "content://a/x") as Request.Refused
        assertTrue(over.tooMany)
    }

    @Test
    fun choosingTakesTheTypesAsked() {
        val one = ask(GET, "image/*") as Request.Choose
        assertEquals(listOf("image/*"), one.types)
        assertFalse(one.multiple)
        val several = ask(GET, ANY, mimeTypes = listOf("application/pdf", "text/plain"),
            multiple = true) as Request.Choose
        assertEquals(listOf("application/pdf", "text/plain"), several.types)
        assertTrue(several.multiple)
        assertEquals(listOf(ANY), (ask(GET) as Request.Choose).types)
    }

    @Test
    fun onlyContentAndFilesAreShown() {
        assertTrue(ask(VIEW, "image/png", "content://a/1") is Request.Show)
        assertTrue(ask(VIEW, data = "file:///storage/a.pdf") is Request.Show)
        assertTrue(ask(VIEW, data = "https://example.com/a.pdf") is Request.Refused)
        assertTrue(ask(VIEW) is Request.Refused)
    }

    @Test
    fun nothingElseIsTaken() {
        for (action in listOf(null, "android.intent.action.PICK",
            "android.intent.action.DELETE", "android.intent.action.MAIN")) {
            assertTrue(ask(action, data = "content://a/1") is Request.Refused)
        }
    }

    @Test
    fun typesMatch() {
        assertTrue(accepts(listOf(ANY), null))
        assertTrue(accepts(listOf("image/*"), "image/jpeg"))
        assertTrue(accepts(listOf("IMAGE/*"), "image/jpeg"))
        assertTrue(accepts(listOf("application/pdf", "audio/*"), "audio/mpeg"))
        assertTrue(accepts(listOf("text/plain; charset=utf-8"), "text/plain"))
        assertFalse(accepts(listOf("image/*"), "video/mp4"))
        assertFalse(accepts(listOf("image/*"), null))
        assertFalse(accepts(listOf("image/png"), "image/jpeg"))
        assertFalse(accepts(emptyList(), "image/png"))
    }
}
