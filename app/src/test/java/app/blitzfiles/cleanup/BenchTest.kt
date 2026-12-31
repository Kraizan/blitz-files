package app.blitzfiles.cleanup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Times a visit over 8,000 made-up photos, into build/reports/cleanup-times.txt. */
class BenchTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun eightThousandPhotos() {
        val made = MadeUp(8_000)
        val more = MadeUp(20, seed = 11).shots
        val items = made.shots.map { it.item }
        val scans = Scans(temporary.newFolder(), made.shots + more)
        val lines = StringBuilder()
        fun <T> timed(what: String, work: () -> T): T {
            val at = System.nanoTime()
            val result = work()
            lines.appendLine("$what ms=${(System.nanoTime() - at) / 1_000_000}" +
                " compared=${scans.compared}")
            return result
        }
        timed("first look, decoding aside") { scans.run(items) }
        timed("open the prints") { PrintCache(scans.cache).close() }
        val memo = timed("open what is remembered") { PhotoMemo.load(scans.memo) }
        timed("make sets, every verdict kept") {
            Similar({ null }, { null }, { _, _ -> null }, verdicts = memo.verdicts,
                twins = memo.twins).sets(memo.comparable(items))
        }
        repeat(3) { timed("visit, nothing new") { scans.run(items) } }
        val decodes = scans.decodes.get()
        timed("visit, 20 new") { scans.run(items + more.map { it.item }) }
        assertEquals(20, scans.decodes.get() - decodes)
        scans.memo.delete()
        timed("prints kept, nothing remembered") { scans.run(items) }
        assertEquals(20, scans.decodes.get() - decodes)
        lines.appendLine("prints bytes=${scans.cache.length()} remembered bytes=${scans.memo.length()}")
        File("build/reports").mkdirs()
        File("build/reports/cleanup-times.txt").writeText(lines.toString())
    }
}
