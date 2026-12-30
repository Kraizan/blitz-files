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

    @Test
    fun longNamesAtLargeTextKeepTheLargerTheBigger() {
        val large = object : Ink by ink {
            override fun width(text: String, type: Type) = ink.width(text, type) * 1.4f
        }
        val sizes = longArrayOf(36_000_000, 34_000, 31, 108_000_000, 37_000, 9_000_000)
        val map = StorageMap.solve(sizes, 360f, 144f,
            names = nameWidths(names, Array(6) { "149 MB" }, large))
        for (a in 0..5) for (b in 0..5) if (sizes[a] > sizes[b]) {
            assertTrue("$a ${map.area(a)} < $b ${map.area(b)}", map.area(a) >= map.area(b) - 1f)
        }
    }

    private fun orders(of: List<Int>): List<List<Int>> = if (of.size < 2) listOf(of)
        else of.flatMap { one -> orders(of - one).map { listOf(one) + it } }

    private fun everyAreaIsNamed(sizes: LongArray, height: Float) {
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
            assertEquals("$at: ${names[type]} is unnamed", names[type], words.firstOrNull()?.text)
            val p = map.cells[type]
            assertEquals("$at: $type", type, map.hit((p[0] + p[2] + p[4] + p[6]) / 4, (p[1] + p[5]) / 2))
        }
        for (a in 0..5) for (b in 0..5) if (sizes[a] > sizes[b]) {
            assertTrue("$at: $a ${map.area(a)} < $b ${map.area(b)}", map.area(a) >= map.area(b) - 1f)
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
        val map = StorageMap.solve(real, 360f, 144f, names = nameWidths(names, values, ink))
        val words = allMapWords(map.cells, map.width, map.height, names, values, ink)
        for (type in intArrayOf(0, 1, 3)) {
            assertEquals("$type", Face.DISPLAY, words[type].first().type.face)
            assertEquals("$type has its size", 2, words[type].size)
        }
    }

    @Test
    fun aMapOfThreeRowsKeepsTheLargeFigureOverRowsOfThirtyFour() {
        // One type dwarfs the rest, which take two rows.
        val sizes = longArrayOf(15_000, 4_000, 9, 160_000, 3, 5)
        val values = arrayOf("15 GB", "4 GB", "9 MB", "160 GB", "3 MB", "5 MB")
        for (height in floatArrayOf(125f, 123f)) {
            val map = StorageMap.solve(sizes, 310f, height, names = nameWidths(short, values, roboto))
            val tops = map.cells.map { it[1] }.distinct().sorted()
            assertEquals("$height", 3, tops.size)
            assertEquals(34f, height - tops[2], 0.01f)
            assertEquals(34f, tops[2] - tops[1], 0.01f)
            val words = allMapWords(map.cells, map.width, map.height, short, values, roboto)
            for (type in 0..5) if (map.cells[type][1] == 0f) {
                assertEquals("$type at $height", Face.DISPLAY, words[type].last().type.face)
                assertEquals("$type has its size", 2, words[type].size)
                val name = words[type].first()
                assertTrue("$type at $height", name.baseline - name.type.sp * 0.73f > 3f)
            } else {
                assertEquals("$type is one line", words[type].first().baseline,
                    words[type].last().baseline, 0.01f)
            }
        }
    }

    /** As wide as Roboto about is, which the owner's screen shows. */
    private val roboto = object : Ink by ink {
        override fun width(text: String, type: Type) = text.length * type.sp * 0.54f
    }

    /** The lower row's words, checked to be inside their areas and apart. */
    private fun lowerRow(
        sizes: LongArray, values: Array<String>, ink: Ink, names: Array<String> = this.names,
    ): List<Pair<Int, List<Word>>> {
        val map = StorageMap.solve(sizes, 360f, 144f, names = nameWidths(names, values, ink))
        val words = allMapWords(map.cells, map.width, map.height, names, values, ink)
        for (a in 0..5) for (b in 0..5) if (sizes[a] > sizes[b]) {
            assertTrue("$a ${map.area(a)} < $b ${map.area(b)}", map.area(a) >= map.area(b) - 1f)
        }
        val low = (0..5).filter { map.cells[it][1] > 0 }
        for (type in low) for (word in words[type]) {
            val middle = word.baseline - ink.ascent(word.type) / 2
            for (x in floatArrayOf(word.x, word.x + ink.width(word.text, word.type))) {
                assertTrue("${word.text} is cut", StorageMap.contains(map.cells[type], x, middle))
            }
        }
        return low.map { it to words[it] }
    }

    private fun onOneLine(row: List<Pair<Int, List<Word>>>, ink: Ink) {
        assertEquals(3, row.size)
        for ((type, words) in row) {
            val (name, size) = words
            assertEquals(short[type], name.text)
            assertEquals(name.baseline, size.baseline, 0f)
            assertEquals(name.x + ink.width(name.text, name.type) + AFTER_NAME, size.x, 0.01f)
        }
        assertEquals(1, row.map { it.second[0].type }.toSet().size)
    }

    @Test
    fun aThinRowHasNameAndSizeOnOneLine() {
        onOneLine(lowerRow(longArrayOf(36_000_000, 34_000, 31, 108_000_000, 37_000, 9_000_000),
            arrayOf("36 GB", "34 MB", "31 kB", "108 GB", "37 MB", "9 GB"), roboto, short)
            .also { row -> assertEquals(setOf(1, 2, 4), row.map { it.first }.toSet()) }, roboto)
        onOneLine(lowerRow(longArrayOf(36_000_000, 16_000_000, 31, 108_000_000, 37_000, 562_000),
            arrayOf("36 GB", "16 GB", "31 kB", "108 GB", "37 MB", "562 MB"), roboto, short)
            .also { row -> assertEquals(setOf(2, 4, 5), row.map { it.first }.toSet()) }, roboto)
    }

    @Test
    fun aRowThatCantFitOneLineTakesTwoAsAWhole() {
        val large = object : Ink by ink {
            override fun width(text: String, type: Type) = ink.width(text, type) * 1.4f
        }
        val row = lowerRow(longArrayOf(36_000_000, 34_000, 31, 108_000_000, 37_000, 9_000_000),
            arrayOf("36 GB", "34 MB", "31 kB", "108 GB", "37 MB", "9 GB"), large)
        for ((type, words) in row) {
            if (words.size > 1) assertTrue("$type", words[1].baseline > words[0].baseline)
        }
    }

    @Test
    fun theRowsAndWidthsAreTheDrawings() {
        val map = StorageMap.solve(longArrayOf(61_000, 38_000, 1_200, 47_000, 9_000, 4_000), 360f, 144f, 70f)
        // Videos, other, images over audio, documents, APK files: 150/116/94 and 130/124/106.
        assertTrue(map.order.toList() == listOf(0, 3, 1, 4, 5, 2))
        val rows = listOf(listOf(0 to 150f, 3 to 116f, 1 to 94f), listOf(4 to 130f, 5 to 124f, 2 to 106f))
        for (row in rows) for ((type, wide) in row) {
            val p = map.cells[type]
            val got = (p[2] + p[4] - p[0] - p[6]) / 2
            assertEquals("$type", wide, got, 4f)
        }
        assertEquals(92f, map.cells[0][5] - 1.5f, 0.01f)
    }
}
