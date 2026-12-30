package app.blitzfiles.design

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorResourcesTest {
    private fun names(folder: String) = Regex("<(?:color|bool) name=\"(\\w+)\"")
        .findAll(File("src/main/res/$folder/colors.xml").readText())
        .map { it.groupValues[1] }.toSet()

    /** A colour that only one theme has crashes the other one, when the view asks for it. */
    @Test
    fun bothThemesHaveEveryColour() {
        val light = names("values")
        val dark = names("values-night")
        assertTrue(light.containsAll(dark))
        // What is left is the same in both themes.
        assertEquals((light - dark).filterNot {
            it.startsWith("launcher") || it.startsWith("play_")
        }, emptyList<String>())
    }

    /** The folder strip and the map write on every type's colour: in light, always in white. */
    @Test
    fun lightTypeColoursCarryWhiteText() {
        val xml = File("src/main/res/values/colors.xml").readText()
        fun colour(name: String) =
            Regex("<color name=\"$name\">#([0-9A-Fa-f]{6})<").find(xml)!!.groupValues[1]
        fun luminance(hex: String) = listOf(0.2126, 0.7152, 0.0722).withIndex().sumOf { (i, share) ->
            val c = hex.substring(i * 2, i * 2 + 2).toInt(16) / 255.0
            share * if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        // Every kind a part of the strip can be; "the rest" is other.
        for (kind in listOf(
            "other", "audio", "image", "video", "doc", "apps", "zip", "pdf", "sheet")) {
            assertEquals(kind, "FFFFFF", colour("on_$kind").uppercase())
            val contrast = 1.05 / (luminance(colour("fill_$kind")) + 0.05)
            assertTrue("$kind $contrast", contrast >= 4.5)
        }
    }
}
