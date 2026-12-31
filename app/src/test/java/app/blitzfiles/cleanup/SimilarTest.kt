package app.blitzfiles.cleanup

import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The matching on pictures made here. It writes what was hit and what was wrongly matched to
 * build/reports/similar.txt.
 */
class SimilarTest {
    private operator fun <T> List<T>.component6() = this[5]
    private operator fun <T> List<T>.component7() = this[6]
    private operator fun <T> List<T>.component8() = this[7]

    /**
     * The kinds of picture are made and matched side by side; each writes its own lines, which
     * are put together in the order the kinds were asked for.
     */
    private class Report {
        private val pool = Executors.newFixedThreadPool(
            (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 8))
        private val parts = ArrayList<Pair<StringBuilder, Future<*>>>()

        fun <R> later(work: (StringBuilder) -> R): Future<R> {
            val lines = StringBuilder()
            return pool.submit(Callable { work(lines) }).also { parts.add(lines to it) }
        }

        /** Waits for every kind. */
        fun text() = parts.joinToString("") { (lines, work) ->
            work.get()
            lines
        }

        fun close() = pool.shutdown()
    }

    private class Made(val print: Print, val photo: Photo, val detail: Detail?)

    private val next = AtomicInteger()

    private fun made(image: BufferedImage, screenshot: Boolean): Made {
        val id = next.getAndIncrement()
        val print = Pictures.print(image, screenshot)
        return Made(print, Photo(id, "/s/DCIM/$id.jpg".toByteArray(), 1000L + id, id.toLong(),
            print.width, print.height, print.hash, print.hash2, print.featureless),
            Pictures.detail(image))
    }

    private fun sets(all: List<Made>): List<List<Photo>> {
        val byId = all.associateBy { it.photo.id }
        // A strict pair asks for both details; only one of the two may have been strict.
        return Similar({ byId[it.id]?.print }, { byId[it.id]?.detail }, { _, _ -> false })
            .sets(all.map { it.photo })!!
    }

    private fun matches(a: Made, b: Made) = Likeness.same(a.print, b.print) &&
        (!a.print.strict && !b.print.strict ||
            a.detail != null && b.detail != null && Likeness.sameText(a.detail, b.detail))

    private fun measure(a: Made, b: Made): String {
        val (tint, light) = Likeness.colour(a.print, b.print)
        val strict = a.print.strict || b.print.strict
        val shape = if (strict) 0f else
            kotlin.math.ln(a.print.width.toFloat() / a.print.height * b.print.height / b.print.width)
        val d = Likeness.difference(a.print.grey, b.print.grey, shape)
        val bits = java.lang.Long.bitCount(a.print.hash xor b.print.hash) +
            java.lang.Long.bitCount(a.print.hash2 xor b.print.hash2)
        val block = if (a.detail != null && b.detail != null)
            Likeness.blockDifference(a.detail, b.detail) else -1f
        return "strict=%b/%b bits=%d tint=%.1f cell=%.1f light=%.1f mean=%.3f part=%.3f block=%.1f".format(
            a.print.strict, b.print.strict, bits, tint, Likeness.worstTint(a.print, b.print), light,
            d.mean, d.part, block)
    }

    private class Pairing(val together: Boolean, val measure: String)

    private fun pairing(first: Made, second: Made) =
        Pairing(sets(listOf(first, second)).size == 1, measure(first, second))

    /** Writes what the grouping made of pairs that are one picture; returns hits and pairs. */
    private fun tell(report: StringBuilder, name: String, pairs: List<Pairing>): Pair<Int, Int> {
        val (matched, missed) = pairs.partition { it.together }
        report.appendLine("HIT  $name: ${matched.size} of ${pairs.size}")
        matched.take(3).forEach { report.appendLine("       hit    ${it.measure}") }
        missed.take(4).forEach { report.appendLine("       missed ${it.measure}") }
        return matched.size to pairs.size
    }

    private fun Report.hits(name: String, pairs: Sequence<Pair<BufferedImage, BufferedImage>>,
        screenshot: Boolean = false) = later { report ->
        tell(report, name, pairs.map { (a, b) ->
            pairing(made(a, screenshot), made(b, screenshot))
        }.toList())
    }

    /**
     * Each scene of [seeds] against every one of the [others] made of it. The scene and its print
     * are made once for them all, and the scenes side by side.
     */
    private fun Report.against(
        seeds: IntRange, others: List<Pair<String, (Int, BufferedImage) -> BufferedImage>>,
    ): List<Future<Pair<Int, Int>>> {
        val scenes = seeds.map { seed ->
            later {
                val scene = Pictures.jpeg(Pictures.scene(seed), 0.92f)
                val first = made(scene, false)
                others.map { (_, other) -> pairing(first, made(other(seed, scene), false)) }
            }
        }
        return others.mapIndexed { at, (name, _) ->
            later { report -> tell(report, name, scenes.map { it.get()[at] }) }
        }
    }

    /** Pictures of which no two are one: how many pairs are matched all the same. */
    private fun Report.falses(
        name: String, pictures: Sequence<BufferedImage>, screenshot: Boolean = false,
    ) = later { report ->
        val all = pictures.map { made(it, screenshot) }.toList()
        var wrong = 0
        var pairs = 0
        for (i in all.indices) for (j in i + 1 until all.size) {
            pairs++
            val a = all[i]
            val b = all[j]
            // Without the hashes' say, which only speeds things up.
            if (matches(a, b)) {
                wrong++
                report.appendLine("       FALSE $i,$j ${measure(a, b)}")
            }
        }
        val featureless = all.count { it.print.featureless }
        report.appendLine("FALSE $name: $wrong of $pairs pairs (${all.size} pictures, " +
            "$featureless featureless)")
        wrong
    }

    @Test
    fun whatIsFoundAndWhatIsNot() {
        val report = Report()
        val (burst, burstFar, resized, rough, small, crop, cropMore, turned) =
            report.against(1..24, listOf(
                "burst: camera 0.6% aside, light +-5%, subject 1%" to { seed, _ ->
                    Pictures.jpeg(Pictures.scene(seed, 0.006f, -0.004f, 0.01f, 1, 1.05f), 0.92f)
                },
                "burst: camera 2% aside, light -10%, subject 3%" to { seed, _ ->
                    Pictures.jpeg(Pictures.scene(seed, 0.02f, 0.012f, 0.03f, 2, 0.9f), 0.92f)
                },
                "resized to 1600, quality 45" to { _, a -> Pictures.sent(a) },
                "resized to 1280, quality 25" to { _, a ->
                    Pictures.jpeg(Pictures.resize(a, 1280), 0.25f)
                },
                "resized to 640" to { _, a -> Pictures.jpeg(Pictures.resize(a, 640), 0.7f) },
                "cropped 2% each side, sent" to { _, a ->
                    Pictures.sent(Pictures.crop(a, 0.02f, 0.02f))
                },
                "cropped 4% off one side" to { _, a ->
                    Pictures.jpeg(Pictures.crop(a, 0.04f, 0f, 0f, 0f), 0.9f)
                },
                "turned by EXIF, sent" to { _, a -> Pictures.sent(Pictures.throughExif(a, 0.9f)) },
            ))

        val chats = (1..10).asSequence().map { Pictures.chat(it, it) }
        val sentChat = report.hits("chat screenshot, resent", chats.map { it to Pictures.sent(it, 0.6f) }, true)
        val pages = (1..8).asSequence().map { Pictures.page(it) }
        report.hits("text page, resent", pages.map { it to Pictures.sent(it, 0.6f) })
        val receipts = (1..8).asSequence().map { Pictures.receipt(it) }
        report.hits("receipt, resent", receipts.map { it to Pictures.sent(it, 0.6f) })
        val papers = (1..8).asSequence().map { Pictures.paper(it) }
        report.hits("photographed page, resent", papers.map { it to Pictures.sent(it) })
        val portraits = (1..16).asSequence().map { Pictures.portrait(it) }
        report.hits("portrait, resent", portraits.map { it to Pictures.sent(it) })

        // Known limits, reported and not asserted.
        report.falses("LIMIT statements, one figure differs", (1..10).asSequence().map { Pictures.statement(it, 1) })

        val different = ArrayList<Future<Int>>()
        different += report.falses("different scenes", (100..219).asSequence().map { Pictures.scene(it, wide = 1200, high = 900) })
        different += report.falses("chats, different", chats + (11..20).asSequence().map { Pictures.chat(it, it) }, true)
        different += report.falses("chats, dark", (1..12).asSequence().map { Pictures.chat(it, it, dark = true) }, true)
        different += report.falses("chats, one layout, other words", (50..61).asSequence().map { Pictures.chat(3, it) }, true)
        different += report.falses("chats, one layout, not named screenshot", (50..61).asSequence().map { Pictures.chat(3, it) })
        different += report.falses("text pages", pages + (20..27).asSequence().map { Pictures.page(it) })
        different += report.falses("receipts, one layout", receipts + (20..27).asSequence().map { Pictures.receipt(it) })
        different += report.falses("receipts, only the total differs", (1..10).asSequence().map { Pictures.receipt(3, it) })
        different += report.falses("statements, all figures differ", (1..10).asSequence().map { Pictures.statement(it) })
        different += report.falses("statements, 3 figures differ", (1..10).asSequence().map { Pictures.statement(it, 3) })
        different += report.falses("photographed pages", (30..45).asSequence().map { Pictures.paper(it) })
        different += report.falses("plain skies", (1..12).asSequence().map { Pictures.sky(it) })
        different += report.falses("dark photos", (1..12).asSequence().map { Pictures.dark(it) })
        different += report.falses("people before one wall", (30..61).asSequence().map { Pictures.portrait(it) })
        different += report.falses("things on a white table", (1..32).asSequence().map { Pictures.product(it) })

        val lines = report.text()
        report.close()
        val wrong = different.sumOf { it.get() }
        File("build/reports").mkdirs()
        File("build/reports/similar.txt").writeText(lines)

        assertEquals(lines, 0, wrong)
        for ((found, of) in listOf(resized, rough, turned).map { it.get() }) {
            assertTrue(lines, found * 10 >= of * 9)
        }
        val (found, of) = burst.get()
        assertTrue(lines, found * 10 >= of * 7)
    }

    /** A print that is only a place in a row, for how sets are put together. */
    private fun place(at: Int) = Print(1000 + at, 1000, 0, 0, false, false, ByteArray(0), ByteArray(0))

    private fun photo(id: Int, path: String, width: Int = 100, size: Long = 10, time: Long = 0) =
        Photo(id, path.toByteArray(), size, time, width, 100, 0, 0, false)

    private fun names(sets: List<List<Photo>>) = sets.map { set -> set.map { String(it.path) } }

    @Test
    fun theBestIsMostPixelsThenLargestThenTheOriginal() {
        val sets = Similar({ place(it.id) }, { null }, { _, _ -> false }, { _, _ -> true }).sets(listOf(
            photo(0, "/s/WhatsApp/IMG-20260101-WA0001.jpg", 200, 20),
            photo(1, "/s/DCIM/small.jpg", 200, 10),
            photo(2, "/s/DCIM/own.jpg", 200, 20),
            photo(3, "/s/DCIM/large.jpg", 400, 5),
        ))!!
        assertEquals(listOf(listOf("/s/DCIM/large.jpg", "/s/DCIM/own.jpg",
            "/s/WhatsApp/IMG-20260101-WA0001.jpg", "/s/DCIM/small.jpg")), names(sets))
    }

    @Test
    fun aSetDoesNotDriftThroughAChain() {
        // Each is like its neighbours only.
        val sets = Similar({ place(it.id) }, { null }, { _, _ -> false },
            { a, b -> kotlin.math.abs(a.width - b.width) <= 1 }).sets(listOf(
            photo(0, "/s/a", 400), photo(1, "/s/b", 300), photo(2, "/s/c", 200)))!!
        assertEquals(listOf(listOf("/s/a", "/s/b")), names(sets))
    }

    @Test
    fun exactCopiesStandOnce() {
        val twins = setOf("/s/a", "/s/a copy")
        val similar = Similar({ place(it.id) }, { null },
            { a, b -> String(a.path) in twins && String(b.path) in twins }, { _, _ -> true })
        val all = listOf(photo(0, "/s/a", time = 1), photo(1, "/s/a copy", time = 2))
        assertTrue(similar.sets(all)!!.isEmpty())
        assertEquals(listOf(listOf("/s/a copy", "/s/b")),
            names(similar.sets(all + photo(2, "/s/b", 50))!!))
    }

    @Test
    fun theCacheKeepsWhatItWasGivenAndGetsOverDamage() {
        val file = File.createTempFile("prints", null)
        try {
            val print = Pictures.print(Pictures.scene(1, wide = 600, high = 450))
            val a = "/s/a.jpg".toByteArray()
            val b = "/s/b.jpg".toByteArray()
            PrintCache(file).run {
                put(a, 1, 2, print)
                put(b, 3, 4, null)
                close()
            }
            val whole = file.length()
            PrintCache(file).run {
                val read = print(entry(a, 1, 2)!!)!!
                assertTrue(read.grey.contentEquals(print.grey) && read.hash == print.hash)
                assertEquals(null, entry(b, 3, 4)!!.summary)
                // Written to since.
                assertEquals(null, entry(a, 1, 3))
                close()
            }
            // Cut short, then garbage: what is sound stays.
            java.io.RandomAccessFile(file, "rw").use { it.setLength(whole - 3) }
            PrintCache(file).run {
                assertTrue(entry(a, 1, 2) != null)
                assertEquals(null, entry(b, 3, 4))
                close()
            }
            file.writeBytes(ByteArray(100) { 7 })
            PrintCache(file).run {
                assertEquals(null, entry(a, 1, 2))
                put(a, 1, 2, print)
                close()
            }
            PrintCache(file).run {
                assertTrue(entry(a, 1, 2) != null)
                close()
            }
        } finally {
            file.delete()
        }
    }
}
