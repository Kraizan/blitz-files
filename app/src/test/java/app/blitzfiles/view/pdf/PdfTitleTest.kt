package app.blitzfiles.view.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

private const val WIDE = 600f
private const val HIGH = 800f

/** A made-up line: [text] at [x], [y], with letters [size] high, each half as wide. */
private class Drawn(
    val text: String, val y: Float, val size: Float = 10f, val x: Float = 40f,
    /** Each character's width, in heights. */
    val advance: Float = 0.5f,
    /** Where the characters from one to another are drawn, if not one after another. */
    val boxes: ((Int, Int) -> List<Box>)? = null,
) {
    fun at(from: Int, to: Int) = boxes?.invoke(from, to) ?: listOf(
        Box(x + from * size * advance, y, x + to * size * advance, y + size))
}

/** Ordinary text, so that there is a height that most lines have. */
private fun body(from: Float = 200f) = (0..5).map {
    Drawn("some ordinary words of the page number $it", from + it * 20)
}

private fun title(vararg lines: Drawn, mostLines: Int = 60): String {
    val all = lines.toList()
    val starts = all.runningFold(0) { at, line -> at + line.text.length + 2 }
    return titleOf(all.joinToString("\r\n") { it.text }, WIDE, HIGH, mostLines) { from, to ->
        val i = starts.indexOfLast { it <= from }
        all[i].at(from - starts[i], to - starts[i])
    }
}

private fun page(vararg lines: Drawn) = title(*lines, *body().toTypedArray())

class PdfTitleTest {
    @Test
    fun theBiggestTextNearTheTopIsTheTitle() {
        assertEquals("Boarding Pass",
            page(Drawn("Skyline Airways", 30f, 12f), Drawn("Boarding Pass", 60f, 20f)))
        // Of two nearly as tall, the upper.
        assertEquals("Water Charges",
            page(Drawn("Water Charges", 40f, 19f), Drawn("Payment Advice", 90f, 20f)))
        // Not in the lower half.
        assertEquals("", title(*body(40f).toTypedArray(), Drawn("Boarding Pass", 500f, 20f)))
        assertEquals("", title())
    }

    @Test
    fun itStandsOutFromTheRest() {
        assertEquals("", page(Drawn("Boarding Pass", 60f, 10.5f)))
        // A little bigger does for a short one high up.
        assertEquals("Boarding Pass", page(Drawn("Boarding Pass", 60f, 11.5f)))
        assertEquals("", page(Drawn("Boarding Pass", 300f, 11.5f)))
        assertEquals("", page(Drawn("A boarding pass for the early flight", 60f, 11.5f)))
    }

    @Test
    fun textThatIsNotWordsIsPassedOver() {
        val not = listOf(
            "Page No .: 1", "Currency : INR", "Date: 4", "Name of holder:", "Yours faithfully,", "a1 2345 6789 0123",
            "Ref 123456789 copy", "Terms {of} use", "write to us@example", "Visit www.example.com",
            "example.co/pay online", "Pune, Delhi, Agra", "Image", "Gate",
            // Cut, or the middle of a sentence.
            "oarding Pass", "and the remainder", ") Boarding Pass", "- continued overleaf",
        )
        for (text in not) assertEquals(text, "", page(Drawn(text, 60f, 20f)))
        assertEquals("Rs.500 Gift Voucher", page(Drawn("Rs.500 Gift Voucher", 60f, 20f)))
        assertEquals("", page(Drawn("A very long heading that runs on well past what any " +
            "title would be", 60f, 14f, x = 0f)))
    }

    @Test
    fun aPassedOverLineDoesNotHideTheTitle() {
        assertEquals("Rent Receipt",
            page(Drawn("Page No .: 1", 20f, 24f), Drawn("Rent Receipt", 60f, 18f)))
    }

    @Test
    fun otherScriptsCount() {
        assertEquals("बिजली का बिल", page(Drawn("बिजली का बिल", 60f, 20f)))
        assertEquals("登机牌凭证", page(Drawn("登机牌凭证", 60f, 20f, advance = 1f)))
        assertEquals("Tarjeta de Embarque", page(Drawn("Tarjeta de Embarque", 60f, 20f)))
    }

    @Test
    fun charactersTooNarrowOrTooFarApartAreColumns() {
        assertEquals("", page(Drawn("Quantity Price Total", 60f, 20f, advance = 0.95f)))
        assertEquals("", page(Drawn("Quantity Price Total", 60f, 20f, advance = 0.2f)))
    }

    /** Words of [text] placed by hand, each [size] high. */
    private fun words(text: String, size: Float, vararg lefts: Float): (Int, Int) -> List<Box> =
        { from, to ->
            if (from == 0 && to == text.length) {
                listOf(Box(40f, 60f, 40f + text.length * 12f, 84f))
            } else {
                val word = text.substring(0, from).count { it == ' ' }
                val left = lefts[word]
                listOf(Box(left, 60f, left + (to - from) * 8f, 60f + size))
            }
        }

    @Test
    fun aTableHeadingHasGapsOrAHeightNoWordHas() {
        val heading = "No Description Unit Price"
        // Its cells stand apart.
        assertEquals("", page(Drawn(heading, 60f, 24f,
            boxes = words(heading, 24f, 40f, 110f, 260f, 340f))))
        // One cell wraps to two lines, which makes the line tall, and no word is.
        assertEquals("", page(Drawn(heading, 60f, 24f,
            boxes = words(heading, 11f, 40f, 64f, 160f, 200f))))
        val charges = "Charges Other Charges Total"
        assertEquals("", page(Drawn(charges, 60f, 24f,
            boxes = words(charges, 11f, 40f, 104f, 152f, 216f))))
    }

    @Test
    fun severalRectanglesApartOrStackedAreNotOneLine() {
        val apart = { _: Int, _: Int ->
            listOf(Box(40f, 60f, 100f, 80f), Box(300f, 60f, 390f, 80f))
        }
        assertEquals("", page(Drawn("Description Amount", 60f, 20f, boxes = apart)))
        val stacked = { _: Int, _: Int ->
            listOf(Box(40f, 60f, 200f, 80f), Box(40f, 85f, 200f, 105f))
        }
        assertEquals("", page(Drawn("Description Amount", 60f, 20f, boxes = stacked)))
    }

    @Test
    fun aRowOfCellsOrARectangleOverOtherTextIsNoTitle() {
        assertEquals("", page(Drawn("Particulars", 60f, 20f),
            Drawn("Quantity", 60f, 20f, x = 250f), Drawn("Amount", 60f, 20f, x = 420f)))
        // One beside it, as a logo's name, is fine.
        assertEquals("Boarding Pass", page(Drawn("Boarding Pass", 60f, 20f),
            Drawn("Skyline", 65f, 10f, x = 450f)))
        assertEquals("", page(Drawn("Unit Description", 60f, 30f),
            Drawn("price each", 75f, 10f, x = 60f)))
    }

    @Test
    fun aShadowIsSaidOnce() {
        val drawn = "Ticket Ticket Information Information"
        val boxes = { from: Int, to: Int ->
            if (from == 0 && to == drawn.length) listOf(Box(40f, 60f, 230f, 80f))
            else listOf(Box(if (from < 14) 40f else 110f, 60f,
                (if (from < 14) 40f else 110f) + (to - from) * 10f, 80f))
        }
        assertEquals("Ticket Information", page(Drawn(drawn, 60f, 20f, boxes = boxes)))
    }

    @Test
    fun aSecondLineOfTheSameHeightBelongs() {
        assertEquals("Certificate of Completion", page(
            Drawn("Certificate of", 60f, 20f), Drawn("Completion", 84f, 20f)))
        // Not one that is smaller, far below, or too long together.
        assertEquals("Certificate of", page(
            Drawn("Certificate of", 60f, 20f), Drawn("Completion", 84f, 14f)))
        assertEquals("Certificate of", page(
            Drawn("Certificate of", 60f, 20f), Drawn("Completion", 130f, 20f)))
        assertEquals("Certificate of Completion", page(
            Drawn("Certificate of Completion", 60f, 20f),
            Drawn("awarded to every single participant", 84f, 20f)))
    }

    @Test
    fun linesAndTimeAreBounded() {
        val late = arrayOf(*body(20f).toTypedArray(), Drawn("Boarding Pass", 300f, 20f))
        assertEquals("Boarding Pass", title(*late))
        assertEquals("", title(*late, mostLines = 6))
        var asked = 0
        val text = "Boarding Pass\nand more words here\nand yet more words"
        assertEquals("", titleOf(text, WIDE, HIGH, 60, { asked > 0 }) { _, _ ->
            asked++
            listOf(Box(40f, 60f, 170f, 80f))
        })
        assertEquals(1, asked)
    }
}
