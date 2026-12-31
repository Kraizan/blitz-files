package app.blitzfiles.cleanup

import kotlin.random.Random

/**
 * Made-up photos with prints: shots of one scene look alike, and scenes of one layout have hashes
 * near enough to be compared. No photo of anyone's.
 */
class MadeUp(count: Int, seed: Int = 7, layouts: Int = maxOf(1, count / 40)) {
    class Shot(val item: Item, val print: Print)

    private val random = Random(seed)
    private val bases = List(layouts) { random.nextLong() to random.nextLong() }
    val shots = ArrayList<Shot>(count)

    init {
        var scene = 0
        while (shots.size < count) {
            val (a, b) = bases[random.nextInt(layouts)]
            val hash = a xor flips(12)
            val hash2 = b xor flips(12)
            val grey = ByteArray(GREY * GREY)
            val phase = random.nextInt(1, 40)
            for (i in grey.indices) {
                grey[i] = (60 + (i % GREY) * phase % 120 + random.nextInt(30)).toByte()
            }
            val colour = ByteArray(COLOUR * COLOUR * 3) {
                (if (it % 3 == 0) 120 else 128).toByte()
            }
            val screenshot = scene % 20 == 0
            for (shot in 0 until minOf(random.nextInt(1, 4), count - shots.size)) {
                val n = shots.size
                val mine = ByteArray(grey.size) { (grey[it] + random.nextInt(-3, 4)).toByte() }
                val folder = if (screenshot) "Screenshots" else "DCIM"
                shots.add(Shot(
                    Item("/s/$folder/$seed-$n.jpg".toByteArray(), 2_000_000L + n, 1_000_000L + n),
                    Print(4000, 3000, hash xor flips(2), hash2 xor flips(2), false, screenshot,
                        mine, colour)))
            }
            scene++
        }
    }

    private fun flips(bits: Int): Long {
        var mask = 0L
        repeat(bits) { mask = mask or (1L shl random.nextInt(64)) }
        return mask
    }
}
