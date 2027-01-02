package app.blitzfiles.design

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The look is decided in design/ and the colour resources, so that it can be changed in one
 * place. Screens must not bring colours, faces, text sizes or radii of their own.
 */
class DesignRulesTest {
    private val rules = mapOf(
        "a colour" to Regex("""\bColor\.(?!alpha|red|green|blue)\w+|0x[Ff]{2}[0-9A-Fa-f]{6}\b|"#[0-9A-Fa-f]{6,8}""""),
        "a typeface" to Regex("""\bTypeface\."""),
        "a text size" to Regex("""textSize = [0-9]|setTextSize\([^)]*, [0-9]|TypeUniformWithConfiguration"""),
        "a radius" to Regex("""cornerRadius|cornerRadii"""),
        "a size" to Regex("""\bdp\(-?[1-9]"""),
    )

    private fun broken(files: Sequence<File>, rules: Map<String, Regex>) = files.flatMap { file ->
        file.readLines().asSequence().withIndex().flatMap { (i, line) ->
            rules.filterValues { it.containsMatchIn(line) }.keys
                .map { "${file.path}:${i + 1} has $it of its own: ${line.trim()}" }
        }
    }.toList()

    @Test
    fun codeTakesItsLookFromDesign() {
        val code = File("src/main/java").walk()
            .filter { it.extension == "kt" && it.parentFile?.name != "design" }
        assertEquals("", broken(code, rules).joinToString("\n"))
    }

    /** Layouts and themes name colours; only colors.xml gives them values. */
    @Test
    fun resourcesNameTheirColours() {
        val xml = File("src/main/res").walk().filter {
            it.extension == "xml" && it.name != "colors.xml" &&
                !it.parentFile!!.name.startsWith("drawable")
        }
        val literal = mapOf("a colour" to Regex("\"#[0-9A-Fa-f]{3,8}\"|>#[0-9A-Fa-f]{3,8}<"))
        assertEquals("", broken(xml, literal).joinToString("\n"))
    }
}
