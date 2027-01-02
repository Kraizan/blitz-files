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
        val same = listOf("viewer_", "paper", "picker_", "play_", "launcher")
        assertEquals(emptyList<String>(),
            (light - dark).filterNot { name -> same.any(name::startsWith) })
    }

    /** Words have to be read on every ground they are written on, in both themes. */
    @Test
    fun wordsStandOutFromTheirGrounds() {
        for (folder in listOf("values", "values-night")) {
            val xml = File("src/main/res/$folder/colors.xml").readText()
            fun luminance(name: String): Double {
                val hex = Regex("<color name=\"$name\">#([0-9A-Fa-f]{6})<").find(xml)!!
                    .groupValues[1]
                return listOf(0.2126, 0.7152, 0.0722).withIndex().sumOf { (i, share) ->
                    val c = hex.substring(i * 2, i * 2 + 2).toInt(16) / 255.0
                    share * if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
                }
            }
            fun check(ink: String, ground: String) {
                val (a, b) = luminance(ink) to luminance(ground)
                val contrast = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
                assertTrue("$folder $ink on $ground: $contrast", contrast >= 4.5)
            }
            for (ground in listOf("background", "surface", "surface_high", "selected")) {
                for (ink in listOf("ink", "ink_soft", "accent")) check(ink, ground)
            }
            check("on_accent", "accent")
            check("on_danger", "danger")
        }
    }
}
