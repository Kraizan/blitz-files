package app.blitzfiles.cleanup

import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.random.Random

/** The long side [PhotoScan] decodes to at least, as a phone's subsampled decode would. */
private const val DECODED = DECODE_SIDE

/** Pictures made for the matching test. No photo of anyone's is read. */
object Pictures {
    private fun canvas(wide: Int, high: Int, draw: Graphics2D.() -> Unit) =
        BufferedImage(wide, high, BufferedImage.TYPE_INT_RGB).also {
            val g = it.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.draw()
            g.dispose()
        }

    private fun Random.colour(low: Int = 0, high: Int = 256) =
        Color(nextInt(low, high), nextInt(low, high), nextInt(low, high))

    /** Sensor noise and a change of exposure. */
    fun expose(image: BufferedImage, seed: Int, noise: Int = 5, gain: Float = 1f) {
        val random = Random(seed)
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        for (i in pixels.indices) {
            val n = if (noise == 0) 0 else random.nextInt(-noise, noise + 1)
            val argb = pixels[i]
            fun channel(shift: Int) =
                ((argb shr shift and 255) * gain + n).toInt().coerceIn(0, 255) shl shift
            pixels[i] = channel(16) or channel(8) or channel(0)
        }
        image.setRGB(0, 0, image.width, image.height, pixels, 0, image.width)
    }

    /**
     * A detailed scene. [dx] and [dy] move the camera, in parts of the width, and [move] the
     * subject in it, as between the shots of a burst.
     */
    fun scene(
        seed: Int, dx: Float = 0f, dy: Float = 0f, move: Float = 0f, shot: Int = 0, gain: Float = 1f,
        wide: Int = 2400, high: Int = 1800,
    ) = canvas(wide, high) {
        val random = Random(seed)
        translate((-dx * wide).toDouble(), (-dy * wide).toDouble())
        val margin = wide / 5
        paint = GradientPaint(0f, 0f, random.colour(60), 0f, high.toFloat(), random.colour(30, 220))
        fillRect(-margin, -margin, wide + margin * 2, high + margin * 2)
        repeat(8) {
            color = random.colour()
            fillRect(random.nextInt(-margin, wide), random.nextInt(-margin, high),
                random.nextInt(wide / 8, wide / 2), random.nextInt(high / 10, high / 2))
        }
        repeat(140) {
            color = random.colour()
            val w = random.nextInt(wide / 60, wide / 9)
            val h = random.nextInt(high / 60, high / 9)
            val x = random.nextInt(-margin, wide + margin)
            val y = random.nextInt(-margin, high + margin)
            if (random.nextBoolean()) fillOval(x, y, w, h) else fillRect(x, y, w, h)
        }
        // The subject.
        val x = (wide * (0.3f + random.nextFloat() * 0.3f + move)).toInt()
        val y = (high * (0.35f + random.nextFloat() * 0.2f)).toInt()
        color = random.colour()
        fillOval(x, y, wide / 8, high / 6)
        color = random.colour()
        fillRect(x - wide / 40, y + high / 6, wide / 6, high / 3)
    }.also { expose(it, seed * 31 + shot, 6, gain) }

    private val WORDS = ("the of to and a in is it you that he was for on are with as his they at " +
        "be this from have or one had by word but not what all were we when your can said there " +
        "meeting tomorrow okay thanks call later money send photo office home dinner train").split(" ")

    private fun Random.words(count: Int) = List(count) { WORDS.random(this) }.joinToString(" ")

    /** A chat on a phone. [layout] places the bubbles and [text] fills them. */
    fun chat(layout: Int, text: Int, dark: Boolean = false) = canvas(1080, 2340) {
        val places = Random(layout)
        val words = Random(text)
        color = if (dark) Color(11, 20, 26) else Color(236, 229, 221)
        fillRect(0, 0, 1080, 2340)
        color = if (dark) Color(32, 44, 51) else Color(0, 128, 105)
        fillRect(0, 0, 1080, 210)
        font = Font("SansSerif", Font.BOLD, 52)
        color = Color.WHITE
        drawString(words.words(2), 150, 150)
        font = Font("SansSerif", Font.PLAIN, 42)
        var y = 260
        while (y < 2100) {
            val lines = places.nextInt(1, 4)
            val mine = places.nextBoolean()
            val w = places.nextInt(420, 820)
            val h = lines * 56 + 40
            val x = if (mine) 1080 - w - 30 else 30
            color = when {
                dark -> if (mine) Color(0, 92, 75) else Color(32, 44, 51)
                else -> if (mine) Color(217, 253, 211) else Color.WHITE
            }
            fillRoundRect(x, y, w, h, 30, 30)
            color = if (dark) Color(233, 237, 239) else Color(17, 27, 33)
            for (line in 0 until lines) {
                drawString(words.words(8).take((w - 60) / 22), x + 30, y + 60 + line * 56)
            }
            y += h + places.nextInt(20, 60)
        }
        color = if (dark) Color(32, 44, 51) else Color.WHITE
        fillRoundRect(20, 2200, 900, 110, 100, 100)
    }

    /** A page of running text. */
    fun page(text: Int) = canvas(1654, 2339) {
        val words = Random(text)
        color = Color.WHITE
        fillRect(0, 0, 1654, 2339)
        color = Color(20, 20, 20)
        font = Font("Serif", Font.BOLD, 56)
        drawString(words.words(4), 150, 220)
        font = Font("Serif", Font.PLAIN, 34)
        for (line in 0 until 40) drawString(words.words(20).take(80), 150, 330 + line * 48)
    }

    /** A receipt: one layout, its items and figures by [figures]; [last] changes only the total. */
    fun receipt(figures: Int, last: Int = figures) = canvas(1080, 1920) {
        val random = Random(figures)
        color = Color(250, 250, 248)
        fillRect(0, 0, 1080, 1920)
        color = Color(30, 30, 30)
        font = Font("Monospaced", Font.BOLD, 60)
        drawString("FRESH MART", 330, 180)
        font = Font("Monospaced", Font.PLAIN, 38)
        drawString("14 Market Road, Jaipur", 220, 250)
        drawString("Bill ${random.nextInt(10000, 99999)}    ${random.nextInt(1, 29)}/03/2026", 100, 340)
        for (i in 0 until 14) {
            drawString(WORDS.random(random).uppercase() + " " + WORDS.random(random).uppercase(), 100, 450 + i * 70)
            drawString("%8.2f".format(java.util.Locale.ROOT, random.nextInt(100, 99999) / 100.0), 760, 450 + i * 70)
        }
        fillRect(100, 1460, 880, 5)
        font = Font("Monospaced", Font.BOLD, 52)
        drawString("TOTAL", 100, 1560)
        drawString("%9.2f".format(java.util.Locale.ROOT, Random(last * 7 + 1).nextInt(10000, 999999) / 100.0), 680, 1560)
        font = Font("Monospaced", Font.PLAIN, 38)
        drawString("Thank you, visit again", 270, 1750)
    }

    /** A bank statement: the same table, with [changed] of its figures different. */
    fun statement(month: Int, changed: Int = 90) = canvas(1654, 2339) {
        val base = Random(5)
        val other = Random(1000 + month)
        color = Color.WHITE
        fillRect(0, 0, 1654, 2339)
        color = Color(10, 60, 130)
        fillRect(0, 0, 1654, 160)
        color = Color.WHITE
        font = Font("SansSerif", Font.BOLD, 60)
        drawString("STATEMENT OF ACCOUNT", 120, 105)
        color = Color(20, 20, 20)
        font = Font("SansSerif", Font.PLAIN, 30)
        var cell = 0
        for (row in 0 until 30) {
            val y = 300 + row * 62
            drawString("%02d/04".format(row + 1), 120, y)
            drawString("UPI transfer " + WORDS.random(base), 320, y)
            for (column in 0 until 3) {
                val figure = base.nextInt(100, 9999999)
                val another = other.nextInt(100, 9999999)
                val swap = cell++ * 37 % 90 < changed
                drawString("%,.2f".format(java.util.Locale.ROOT, (if (swap) another else figure) / 100.0),
                    850 + column * 250, y)
            }
            color = Color(210, 210, 210)
            fillRect(100, y + 16, 1450, 2)
            color = Color(20, 20, 20)
        }
    }

    /** A sheet of paper photographed on a desk, in uneven light. */
    fun paper(text: Int) = canvas(2400, 1800) {
        val words = Random(text)
        color = Color(120, 90, 60)
        fillRect(0, 0, 2400, 1800)
        paint = GradientPaint(0f, 0f, Color(235, 232, 225), 2400f, 1800f, Color(175, 172, 168))
        fillRect(450, 120, 1500, 1560)
        color = Color(45, 45, 50)
        font = Font("Serif", Font.PLAIN, 40)
        for (line in 0 until 24) drawString(words.words(18).take(66), 540, 250 + line * 58)
    }.also { expose(it, text, 4) }

    fun sky(seed: Int) = canvas(2400, 1800) {
        val random = Random(seed)
        paint = GradientPaint(0f, 0f, Color(90 + random.nextInt(20), 140 + random.nextInt(20), 215),
            0f, 1800f, Color(180 + random.nextInt(20), 205 + random.nextInt(20), 240))
        fillRect(0, 0, 2400, 1800)
    }.also { expose(it, seed, 4) }

    fun dark(seed: Int) = canvas(2400, 1800) {
        val random = Random(seed)
        color = Color(8, 8, 10)
        fillRect(0, 0, 2400, 1800)
        repeat(12) {
            color = random.colour(10, 60)
            fillOval(random.nextInt(2400), random.nextInt(1800), random.nextInt(100, 500),
                random.nextInt(100, 500))
        }
    }.also { expose(it, seed, 6) }

    /** Different people before one wall. */
    fun portrait(seed: Int, wall: Int = 1) = canvas(1800, 2400) {
        val back = Random(wall)
        val person = Random(seed)
        paint = GradientPaint(0f, 0f, back.colour(90, 200), 1800f, 2400f, back.colour(90, 200))
        fillRect(0, 0, 1800, 2400)
        repeat(6) {
            color = back.colour(80, 200)
            fillRect(back.nextInt(1800), back.nextInt(900), back.nextInt(100, 400), back.nextInt(100, 300))
        }
        val x = 700 + person.nextInt(-150, 150)
        val y = 650 + person.nextInt(-100, 100)
        color = person.colour(30, 230)
        fillRoundRect(x - 250, y + 550, 900, 1600, 300, 300)
        color = Color(150 + person.nextInt(80), 110 + person.nextInt(70), 90 + person.nextInt(60))
        fillOval(x, y, 420, 560)
        color = person.colour(10, 90)
        fillArc(x - 30, y - 40, 480, 400, 0, 180)
        fillOval(x + 100, y + 220, 50, 30)
        fillOval(x + 270, y + 220, 50, 30)
    }.also { expose(it, seed, 5) }

    /** A thing on a white table, as for selling it. */
    fun product(seed: Int) = canvas(2000, 2000) {
        val random = Random(seed)
        color = Color(244, 244, 242)
        fillRect(0, 0, 2000, 2000)
        color = random.colour(20, 200)
        fillRoundRect(600, 600, random.nextInt(500, 900), random.nextInt(500, 900), 80, 80)
        repeat(8) {
            color = random.colour()
            fillOval(random.nextInt(650, 1200), random.nextInt(650, 1200), random.nextInt(40, 200),
                random.nextInt(40, 200))
        }
    }.also { expose(it, seed, 4) }

    fun resize(image: BufferedImage, long: Int): BufferedImage {
        var from = image
        while (maxOf(from.width, from.height) / 2 >= long) {
            from = scaled(from, from.width / 2, from.height / 2)
        }
        val scale = long.toDouble() / maxOf(from.width, from.height)
        return scaled(from, Math.round(from.width * scale).toInt(), Math.round(from.height * scale).toInt())
    }

    private fun scaled(image: BufferedImage, wide: Int, high: Int) = canvas(wide, high) {
        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        drawImage(image, 0, 0, wide, high, null)
    }

    fun jpeg(image: BufferedImage, quality: Float): BufferedImage {
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        writer.output = ImageIO.createImageOutputStream(out)
        val how = writer.defaultWriteParam
        how.compressionMode = ImageWriteParam.MODE_EXPLICIT
        how.compressionQuality = quality
        writer.write(null, IIOImage(image, null, null), how)
        writer.output.let { (it as javax.imageio.stream.ImageOutputStream).flush() }
        writer.dispose()
        return ImageIO.read(ByteArrayInputStream(out.toByteArray()))
    }

    /** As a messaging app sends it. */
    fun sent(image: BufferedImage, quality: Float = 0.45f) =
        jpeg(if (maxOf(image.width, image.height) > 1600) resize(image, 1600) else image, quality)

    /** [part] cut from each side. */
    fun crop(image: BufferedImage, left: Float, top: Float, right: Float = left, bottom: Float = top) =
        image.getSubimage((image.width * left).toInt(), (image.height * top).toInt(),
            (image.width * (1 - left - right)).toInt(), (image.height * (1 - top - bottom)).toInt())

    /**
     * The picture as a camera held sideways stores it, then turned upright by what EXIF says
     * (6), with the same matrix the viewer uses.
     */
    fun throughExif(image: BufferedImage, quality: Float): BufferedImage {
        val stored = BufferedImage(image.height, image.width, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            stored.setRGB(y, image.width - 1 - x, image.getRGB(x, y))
        }
        val read = jpeg(stored, quality)
        val m = app.blitzfiles.view.Orientation(6, read.width, read.height).matrix()
        val upright = BufferedImage(read.height, read.width, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until read.height) for (x in 0 until read.width) {
            upright.setRGB((m[0] * (x + 0.5f) + m[1] * (y + 0.5f) + m[2]).toInt(),
                (m[3] * (x + 0.5f) + m[4] * (y + 0.5f) + m[5]).toInt(), read.getRGB(x, y))
        }
        return upright
    }

    /** What the phone would make of it: decoded smaller by a power of two, then told apart. */
    fun print(image: BufferedImage, screenshot: Boolean = false): Print {
        val (pixels, wide, high) = decoded(image, DECODED)
        return Print.of(pixels, wide, high, image.width, image.height, screenshot)
    }

    fun detail(image: BufferedImage): Detail {
        val (pixels, wide, high) = decoded(image, DETAIL)
        return Detail.of(pixels, wide, high)
    }

    private fun decoded(image: BufferedImage, least: Int): Triple<IntArray, Int, Int> {
        val sample = sampleFor(image.width, image.height, least)
        val wide = image.width / sample
        val high = image.height / sample
        val all = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        val pixels = IntArray(wide * high) { i ->
            val x0 = i % wide * sample
            val y0 = i / wide * sample
            var r = 0
            var g = 0
            var b = 0
            for (y in y0 until y0 + sample) for (x in x0 until x0 + sample) {
                val argb = all[y * image.width + x]
                r += argb shr 16 and 255
                g += argb shr 8 and 255
                b += argb and 255
            }
            val n = sample * sample
            -0x1000000 or (r / n shl 16) or (g / n shl 8) or (b / n)
        }
        return Triple(pixels, wide, high)
    }
}
