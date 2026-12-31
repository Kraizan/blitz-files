package app.blitzfiles.cleanup

import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharpnessTest {
    private fun blur(image: BufferedImage, side: Int) = ConvolveOp(
        Kernel(side, side, FloatArray(side * side) { 1f / (side * side) }), ConvolveOp.EDGE_NO_OP, null,
    ).filter(image, null)

    private fun photo(
        name: String, sharpness: Float, width: Int = 4000, size: Long = 10, time: Long = 0,
    ) = Photo(name.hashCode(), name.toByteArray(), size, time, width, 3000, 0, 0, false, sharpness)

    private fun order(vararg photos: Photo) = bestFirst(photos.toList()).map { String(it.path) }

    @Test
    fun aBlurredCopyScoresLowerAndABurstShotAboutTheSame() {
        for (seed in 1..3) {
            val scene = Pictures.jpeg(Pictures.scene(seed, wide = 4000, high = 3000), 0.92f)
            val sharp = Pictures.print(scene).sharpness
            // Three pixels of the original, under one of the decoded.
            assertTrue(Pictures.print(blur(scene, 3)).sharpness < sharp * 0.85f)
            assertTrue(Pictures.print(blur(scene, 9)).sharpness < sharp * 0.3f)
            val next = Pictures.jpeg(Pictures.scene(seed, 0.006f, -0.002f, 0.01f, 1, 1.05f, 4000, 3000), 0.92f)
            assertEquals(1f, Pictures.print(next).sharpness / sharp, 0.1f)
        }
    }

    @Test
    fun resolutionThenSharpnessThenTheRest() {
        assertEquals(listOf("large", "sharp", "soft"),
            order(photo("soft", 0.02f, size = 30), photo("sharp", 0.08f), photo("large", 0.01f, 5000)))
    }

    @Test
    fun nearlyAsSharpIsATie() {
        assertEquals(listOf("big", "crisp", "blurred"), order(
            photo("crisp", 0.100f), photo("big", 0.090f, size = 20), photo("blurred", 0.050f, size = 30)))
    }

    @Test
    fun theOrderDoesNotDependOnHowTheSetCame() {
        // Each is near its neighbour, the ends are not: ranks must not chain.
        val set = listOf(photo("a", 0.100f, size = 1), photo("b", 0.090f, size = 2),
            photo("c", 0.080f, size = 3), photo("d", 0.070f, size = 4))
        for (turned in listOf(set, set.reversed(), listOf(set[2], set[0], set[3], set[1]))) {
            assertEquals(listOf("b", "a", "d", "c"), bestFirst(turned).map { String(it.path) })
        }
    }

    @Test
    fun setsAreOfferedSharpestFirst() {
        val similar = Similar({ Print(1, 1, 0, 0, false, false, ByteArray(0), ByteArray(0)) },
            { null }, { _, _ -> false }, { _, _ -> true })
        val sets = similar.sets(listOf(photo("soft", 0.02f, size = 30), photo("sharp", 0.08f)))!!
        assertEquals("sharp", String(sets.single().first().path))
    }

    @Test
    fun sharpnessIsKeptInBothFiles() {
        val folder = kotlin.io.path.createTempDirectory().toFile()
        try {
            val print = Pictures.print(Pictures.scene(1, wide = 600, high = 450))
            val item = Item("/s/a.jpg".toByteArray(), 1, 2)
            val prints = File(folder, "prints")
            PrintCache(prints).run {
                put(item.path, 1, 2, print)
                close()
            }
            val cache = PrintCache(prints)
            val entry = cache.entry(item.path, 1, 2)!!
            assertEquals(print.sharpness, entry.summary!!.sharpness, 0f)
            assertEquals(print.sharpness, cache.print(entry)!!.sharpness, 0f)
            cache.close()
            val memo = File(folder, "photos")
            PhotoMemo().run {
                add(item, entry.summary)
                save(memo)
            }
            assertEquals(print.sharpness,
                PhotoMemo.load(memo).comparable(listOf(item)).single().sharpness, 0f)
        } finally {
            folder.deleteRecursively()
        }
    }
}
