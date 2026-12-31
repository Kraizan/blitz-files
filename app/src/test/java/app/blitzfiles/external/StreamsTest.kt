package app.blitzfiles.external

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val APP = "app.blitzfiles"

private object Endless : InputStream() {
    override fun read() = 0
    override fun read(b: ByteArray) = b.size
}

private object Broken : InputStream() {
    override fun read(): Int = throw IOException("revoked")
    override fun read(b: ByteArray): Int = throw SecurityException("revoked")
}

class StreamsTest {
    private fun failure(
        from: InputStream, limit: Long, cancelled: () -> Boolean = { false },
    ): Failure? = try {
        copyLimited(from, ByteArrayOutputStream(), limit, Failure.TOO_BIG, cancelled) {}
        null
    } catch (e: CopyFailed) {
        e.failure
    }

    @Test
    fun aStreamWithoutAnEndStopsAtTheLimit() =
        assertEquals(Failure.TOO_BIG, failure(Endless, 3L shl 20))

    @Test
    fun exactlyTheLimitFits() {
        assertEquals(null, failure(ByteArray(10).inputStream(), 10))
        assertEquals(Failure.TOO_BIG, failure(ByteArray(11).inputStream(), 10))
    }

    @Test
    fun cancellingAndRevokingAreSaid() {
        assertEquals(Failure.CANCELLED, failure(Endless, Long.MAX_VALUE) { true })
        assertEquals(Failure.CANNOT_READ, failure(Broken, 10))
    }

    @Test
    fun someSpaceStaysFree() {
        assertEquals(0L, limitFor(SPARE - 1))
        assertEquals(10L, limitFor(SPARE + 10))
        assertEquals(LOOK_MOST, limitFor(Long.MAX_VALUE, LOOK_MOST))
        // Past what 32 bits can count.
        assertTrue(limitFor(1L shl 40) > 1L shl 32)
    }

    @Test
    fun theAppsOwnFilesAreKnownByWhereTheyAre() {
        assertTrue(isOwnFile("/data/data/$APP/shared_prefs/settings.xml", APP))
        assertTrue(isOwnFile("/data/user/0/$APP/cache/zip/a", APP))
        assertTrue(isOwnFile("/storage/emulated/0/Android/data/$APP/files/a", APP))
        assertFalse(isOwnFile("/storage/emulated/0/$APP/a", APP))
        assertFalse(isOwnFile("/data/user/0/com.other/a", APP))
    }

    @Test
    fun onlySharedStorageIsTakenFromAPath() {
        assertTrue(isShared("/storage/emulated/0/Download/a", APP))
        assertFalse(isShared("/data/local/tmp/a", APP))
        assertFalse(isShared("/proc/self/maps", APP))
        assertFalse(isShared("/storage/emulated/0/Android/data/$APP/files/a", APP))
        assertFalse(isShared("/storage/emulated/0/a (deleted)", APP))
    }
}
