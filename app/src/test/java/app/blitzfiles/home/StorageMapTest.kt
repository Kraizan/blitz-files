package app.blitzfiles.home

import app.blitzfiles.design.Style
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageMapTest {
    /** Videos, images, apps and system, other files, audio, documents, in GB. */
    private val phones = listOf(
        longArrayOf(61, 38, 1, 47, 9, 4),
        longArrayOf(0, 0, 0, 160, 0, 0),
        longArrayOf(0, 0, 0, 0, 0, 0),
        longArrayOf(200, 1, 0, 2, 0, 0),
        longArrayOf(142, 52, 0, 33, 6, 3),
        longArrayOf(10, 10, 10, 10, 10, 10),
        longArrayOf(1, 100, 1, 99, 1, 1),
        longArrayOf(100, 100, 10, 9, 0, 0),
    ) + Random(7).let { random ->
        List(2000) { LongArray(6) { random.nextLong(0, 1L shl random.nextInt(1, 40)) } }
    }

    /** Phone, narrow, small phone, landscape and the strip at large text: width and height. */
    private val screens = listOf(360f to 144f, 300f to 144f, 360f to 112f, 424f to 64f, 360f to 14f)

    private fun each(test: (String, LongArray, StorageMap) -> Unit) {
        for ((width, height) in screens) for (sizes in phones) {
            test("${sizes.toList()} in $width x $height", sizes,
                StorageMap.solve(sizes, width, height))
        }
    }

    @Test
    fun moreSpaceNeverHasASmallerArea() = each { name, sizes, map ->
        for (a in 0..5) for (b in 0..5) if (sizes[a] > sizes[b]) {
            assertTrue("$name: $a ${map.area(a)} < $b ${map.area(b)}",
                map.area(a) >= map.area(b) - 1f)
        }
    }

    @Test
    fun areasFillTheBlockExactly() = each { name, _, map ->
        val whole = map.width * map.height
        assertEquals(name, whole, (0..5).map { map.area(it) }.sum(), whole * 0.0005f)
    }

    @Test
    fun thereAreNoGapsOrOverlaps() {
        for (sizes in phones.take(8)) {
            val map = StorageMap.solve(sizes, 360f, 144f)
            var y = 0.37f
            while (y < map.height) {
                var x = 0.41f
                while (x < map.width) {
                    assertEquals(1, (0..5).count { StorageMap.contains(map.cells[it], x, y) })
                    x += 3.3f
                }
                y += 3.7f
            }
        }
    }

    @Test
    fun minimumsHoldAndThereAreNoSlivers() = each { name, _, map ->
        for (type in 0..5) {
            val p = map.cells[type]
            val high = p[5] - p[1]
            if (map.height >= 48) assertTrue("$name: $type is $high high", high >= 47.5f)
            // Halfway down, the width that is touched.
            val wide = (p[2] + p[4] - p[0] - p[6]) / 2
            assertTrue("$name: $type is $wide wide", wide >= minOf(48f, map.width / 6) - 0.5f)
            assertTrue("$name: $type crosses itself", p[2] > p[0] && p[4] > p[6])
        }
    }

    @Test
    fun touchAgreesWithWhatIsDrawn() = each { name, _, map ->
        for (type in 0..5) {
            val p = map.cells[type]
            assertEquals(name, type, map.hit((p[0] + p[2] + p[4] + p[6]) / 4, (p[1] + p[5]) / 2))
        }
        assertEquals(name, -1, map.hit(-1f, 1f))
    }

    @Test
    fun largestFirst() = each { _, sizes, map ->
        for (i in 1..5) assertTrue(sizes[map.order[i - 1]] >= sizes[map.order[i]])
    }

    @Test
    fun aZeroIsSmallAndADominantTypeIsBig() {
        val map = StorageMap.solve(phones[1], 360f, 144f)
        for (type in intArrayOf(0, 1, 2, 4, 5)) assertTrue(map.area(3) > map.area(type) * 3)
    }

    /** The outlines as they are drawn: into the arrays a view holds, then traced point by point. */
    private fun drawn(map: StorageMap): List<List<Pair<Float, Float>>> {
        val shown = StorageMap.blank()
        for (i in shown.indices) map.cells[i].copyInto(shown[i])
        return shown.map { points ->
            val out = ArrayList<Pair<Float, Float>>()
            StorageMap.trace(points, { x, y -> out.add(x to y) }, { x, y -> out.add(x to y) })
            out
        }
    }

    @Test
    fun theDrawnOutlineHasOnlyTheAreasOwnCorners() = each { name, _, map ->
        drawn(map).forEachIndexed { type, outline ->
            assertEquals("$name: $type", 4, outline.size)
            val p = map.cells[type]
            assertEquals("$name: $type",
                (0..3).map { p[it * 2] to p[it * 2 + 1] }, outline)
            // Two corners at the top of its row and two at the foot, inside the block.
            val top = p[1]
            val foot = p[5]
            assertTrue("$name: $type", foot > top && foot <= map.height)
            assertEquals("$name: $type", listOf(top, top, foot, foot), outline.map { it.second })
            for ((x, _) in outline) assertTrue("$name: $type at $x", x >= 0 && x <= map.width)
            // No corner strays further from the others than the area is wide and its cut leans.
            val wide = outline[1].first - outline[0].first
            val spread = outline.maxOf { it.first } - outline.minOf { it.first }
            assertTrue("$name: $type spreads $spread",
                spread <= wide + (foot - top) * Style.TAN + 0.01f)
        }
    }

    @Test
    fun drawnAreasDontOverlapAndFillTheBlock() {
        for (sizes in phones.take(8)) for ((width, height) in screens) {
            val map = StorageMap.solve(sizes, width, height)
            val outlines = drawn(map).map { o -> o.flatMap { listOf(it.first, it.second) }.toFloatArray() }
            var y = 0.37f
            while (y < height) {
                var x = 0.41f
                while (x < width) {
                    assertEquals("${sizes.toList()} at $x, $y",
                        1, outlines.count { StorageMap.contains(it, x, y) })
                    x += 2.3f
                }
                y += 1.7f
            }
        }
    }

    /** Text a little wider than the phone's, so that what fits here fits there. */
    private val ink = object : Ink {
        override fun width(text: String, type: Type) =
            text.length * type.sp * if (type.face == Face.DISPLAY) 0.72f else 0.58f
        override fun ascent(type: Type) = type.sp * if (type.face == Face.DISPLAY) 1.16f else 0.928f
        override fun descent(type: Type) = type.sp * if (type.face == Face.DISPLAY) 0.288f else 0.244f
        override fun sp(value: Float) = value
    }

    private val names = arrayOf("Videos", "Images", "Apps & system", "Other files", "Audio", "Documents")

    /** Names of one short word or two, for the rules of a thin row. */
    private val short = arrayOf("Videos", "Images", "APK files", "Other", "Audio", "Documents")

    @Test
    fun aPhoneThatIsMostlyAppsAndSystemNamesEveryArea() {
        // Videos, images, apps and system, other files, audio, documents, in MB.
        val real = longArrayOf(36_000, 16_000, 107_000, 900, 31, 50)
        for (height in floatArrayOf(144f, 112f, 64f)) everyAreaIsNamed(real, height)
    }

    /** The six as `--es storage` takes them, in MB, turned into the map's order. */
    private fun phone(videos: Long, images: Long, system: Long, other: Long, audio: Long,
        documents: Long) = longArrayOf(videos, images, system, other, audio, documents)

    private val cases = listOf(
        phone(62_000, 41_000, 45_000, 9_000, 14_000, 6_000),
        phone(3_000, 2_000, 103_500, 1_000, 5, 500),
        phone(200_000, 1_000, 14_000, 500, 200, 300),
        phone(20_000, 20_000, 20_000, 20_000, 20_000, 20_000),
        phone(40_000, 16_000, 0, 0, 0, 0),
    )

    private fun values(sizes: LongArray) = Array(6) {
        val mb = sizes[it]
        if (mb >= 1000) "${mb / 1000} GB" else "$mb MB"
    }

    /** Words as large text makes them. */
    private fun scaled(scale: Float) = object : Ink by roboto {
        override fun width(text: String, type: Type) = roboto.width(text, type) * scale
        override fun ascent(type: Type) = roboto.ascent(type) * scale
        override fun descent(type: Type) = roboto.descent(type) * scale
        override fun sp(value: Float) = value * scale
    }

    @Test
    fun areasFollowSizeAndEveryNameAndSizeIsWhole() {
        for (scale in floatArrayOf(1f, 1.3f)) for (sizes in cases) {
            val ink = scaled(scale)
            val values = values(sizes)
            val widths = nameWidths(names, values, ink)
            val height = 144f + lowRow(ink) - 34f
            val map = StorageMap.solve(sizes, 360f, height, names = widths)
            val at = "${sizes.toList()} at $scale: ${map.memory}"
            assertTrue(at, map.rows.size in 2..3)
            for (a in 0..5) for (b in 0..5) if (sizes[a] > sizes[b]) {
                assertTrue("$at: $a ${map.area(a)} < $b ${map.area(b)}",
                    map.area(a) >= map.area(b) - 1f)
            }
            assertEquals(at, 360f * height, (0..5).map { map.area(it) }.sum(), 30f)
            var from = 0
            for (count in map.rows) {
                val row = (from until from + count).map { map.cells[map.order[it]] }
                assertEquals(at, 360f, row.last()[2], 0f)
                assertEquals(at, 0f, row.first()[0], 0f)
                for (i in 1 until row.size) assertEquals(at, row[i - 1][2], row[i][0], 0f)
                from += count
            }
            val words = allMapWords(map.cells, map.width, map.height, names, values, ink)
            for (type in 0..5) {
                assertTrue("$at: $type", words[type].size >= 2)
                val p = map.cells[type]
                val top = if (p[1] > 0) p[1] + MAP_GAP / 2 else 0f
                val foot = if (p[5] < height) p[5] - MAP_GAP / 2 else height
                val first = words[type].first()
                val last = words[type].last()
                val over = first.baseline - ink.ascent(first.type) - top
                val under = foot - last.baseline - ink.descent(Type.AREA_VALUE)
                assertTrue("$at: $type $over over", over >= PAD - 0.01f)
                assertTrue("$at: $type $under under", under >= PAD - 0.01f)
                // The row's areas end their words on one line.
                for (other in 0..5) if (map.cells[other][1] == p[1]) {
                    assertEquals("$at: $type and $other", last.baseline,
                        words[other].last().baseline, 0.01f)
                }
                for (word in words[type]) {
                    val wide = ink.width(word.text, word.type) +
                        if (word.unit.isEmpty()) 0f else ink.width(word.unit, word.type.unit)
                    val middle = word.baseline - ink.ascent(word.type) / 2
                    for (x in floatArrayOf(word.x, word.x + wide)) {
                        assertTrue("$at: ${word.text} is cut",
                            StorageMap.contains(map.cells[type], x, middle))
                    }
                }
            }
        }
    }

    @Test
    fun aMuchLargerTypeIsClearlyLargerAndEqualOnesAreEqual() {
        val values = values(cases[1])
        val map = StorageMap.solve(cases[1], 360f, 144f, names = nameWidths(names, values, roboto))
        for (type in intArrayOf(0, 1, 3, 4, 5)) assertTrue("$type", map.area(2) > map.area(type) * 3)
        val same = StorageMap.solve(cases[3], 360f, 144f,
            names = nameWidths(Array(6) { "Files" }, values(cases[3]), roboto))
        for (type in 0..5) assertEquals(360f * 144f / 6, same.area(type), 40f)
    }

    @Test
    fun aSmallChangeKeepsTheLayoutAndALargeOneMovesIt() {
        val sizes = phone(50_000, 49_000, 30_000, 9_000, 8_900, 6_000)
        val widths = nameWidths(names, values(sizes), roboto)
        fun solve(of: LongArray, last: MapMemory?) =
            StorageMap.solve(of, 360f, 144f, names = widths, last = last)
        val first = solve(sizes, null)
        val swapped = sizes.copyOf().also { it[1] = 51_000; it[4] = 9_100 }
        val next = solve(swapped, MapMemory.parse(first.memory.toString()))
        assertEquals(first.order.toList(), next.order.toList())
        assertEquals(first.rows.toList(), next.rows.toList())
        val grown = solve(sizes.copyOf().also { it[1] = 90_000 }, first.memory)
        assertEquals(1, grown.order[0])
    }

    @Test
    fun whatIsRememberedIsRefusedIfItMakesNoSense() {
        for (text in listOf(null, "", "012345", "012345/33x", "012344/33", "012345/32", "12/2")) {
            assertEquals(text, null, MapMemory.parse(text)?.toString())
        }
        assertEquals("503214/24", MapMemory.parse("503214/24").toString())
    }

    private fun orders(of: List<Int>): List<List<Int>> = if (of.size < 2) listOf(of)
        else of.flatMap { one -> orders(of - one).map { listOf(one) + it } }

    private fun everyAreaIsNamed(sizes: LongArray, base: Float) {
        // The map as the app makes it: higher by what its rows' room asks.
        val height = if (base < 112f) base else base + lowRow(ink) - 34f
        val map = StorageMap.solve(sizes, 360f, height, names = nameWidths(names, Array(6) { "149 MB" }, ink))
        val at = "${sizes.toList()} at $height"
        val all = allMapWords(
            map.cells, map.width, map.height, names, Array(6) { "149 MB" }, ink)
        // One style in each area, and one along each row.
        val styles = listOf(
            setOf(Type.AREA_TALL_NAME, Type.AREA_FIGURE), setOf(Type.AREA_MID_NAME, Type.AREA_MID_FIGURE),
            setOf(Type.AREA_NAME, Type.AREA_VALUE), setOf(Type.AREA_SMALLER, Type.AREA_SMALLER_VALUE))
        val used = all.map { words ->
            val style = styles.indices.filter { s -> words.all { it.type in styles[s] } }
            assertEquals("$at: mixed ${words.map { it.type }}", 1, style.size)
            for (word in words) if (word.unit.isNotEmpty()) {
                assertEquals("$at: unit", word.type.unit == Type.AREA_MID_UNIT,
                    word.type == Type.AREA_MID_FIGURE)
            }
            style.single()
        }
        for (a in 0..5) for (b in 0..5) if (map.cells[a][1] == map.cells[b][1]) {
            assertEquals("$at: neighbours differ", used[a], used[b])
        }
        for (type in 0..5) {
            val words = all[type]
            // A name of several words may be over two lines.
            val named = words.filter { it.type.face == words[0].type.face &&
                it.type == words[0].type }.joinToString(" ") { it.text }
            assertEquals("$at: ${names[type]} is unnamed", names[type], named)
            val p = map.cells[type]
            assertEquals("$at: $type", type, map.hit((p[0] + p[2] + p[4] + p[6]) / 4, (p[1] + p[5]) / 2))
        }
        // In a map this low a long name, or a row that must be full, may make its area the wider.
        // Between two types of almost no size, only their words say how wide each is.
        if (height >= 144f) for (a in 0..5) for (b in 0..5) if (sizes[a] > sizes[b] &&
            sizes[a] > sizes.sum() / 100) {
            assertTrue("$at: $a ${map.area(a)} < $b ${map.area(b)}", map.area(a) >= map.area(b) - 10f)
        }
        assertEquals(at, 360f * height, (0..5).map { map.area(it) }.sum(), 360f * height * 0.0005f)
    }

    @Test
    fun fiveSmallTypesInAnyOrderAreAllNamed() {
        for (order in orders(listOf(0, 1, 2, 4, 5))) {
            val sizes = LongArray(6)
            sizes[3] = 160_000_000
            order.forEachIndexed { i, type -> sizes[type] = 120_000L - i * 17_000 }
            for (height in floatArrayOf(144f, 112f)) everyAreaIsNamed(sizes, height)
        }
    }

    @Test
    fun aPhoneWithMostlyOtherNamesEveryArea() {
        // Videos, images, apps and system, other files, audio, documents, in MB.
        val real = longArrayOf(36_000, 16_000, 149, 108_000, 31, 50)
        for (height in floatArrayOf(144f, 112f, 64f)) everyAreaIsNamed(real, height)
    }

    @Test
    fun narrowAreasUpAboveKeepTheDisplayFace() {
        val real = longArrayOf(36_000, 16_000, 149, 108_000, 31, 50)
        val values = arrayOf("36 GB", "16 GB", "149 MB", "108 GB", "31 MB", "50 MB")
        val height = 144f + lowRow(ink) - 34f
        val map = StorageMap.solve(real, 360f, height, names = nameWidths(names, values, ink))
        val words = allMapWords(map.cells, map.width, map.height, names, values, ink)
        for (type in intArrayOf(0, 1, 3)) {
            assertEquals("$type", Face.DISPLAY, words[type].first().type.face)
            assertEquals("$type has its size", 2, words[type].size)
        }
    }

    /** As wide as Roboto about is, which the owner's screen shows. */
    private val roboto = object : Ink by ink {
        override fun width(text: String, type: Type) = text.length * type.sp * 0.54f
    }
}
