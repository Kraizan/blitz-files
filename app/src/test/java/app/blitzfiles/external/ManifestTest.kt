package app.blitzfiles.external

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class ManifestTest {
    private fun parse(path: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File(path)).documentElement

    private fun Element.all(tag: String): List<Element> =
        getElementsByTagName(tag).let { list -> List(list.length) { list.item(it) as Element } }

    private val manifest = parse("src/main/AndroidManifest.xml")

    private fun names(element: Element, tag: String) =
        element.all(tag).map { it.getAttribute("android:name").substringAfterLast('.') }

    @Test
    fun onlyTheTwoScreensAreExported() {
        val exported = listOf("activity", "service", "provider", "receiver")
            .flatMap { manifest.all(it) }
            .filter { it.getAttribute("android:exported") == "true" }
            .map { it.getAttribute("android:name") }
        assertEquals(listOf(".MainActivity", ".external.ExternalActivity"), exported)
    }

    @Test
    fun theOtherScreenTakesTheseAndNoMore() {
        val screen = manifest.all("activity")
            .single { it.getAttribute("android:name") == ".external.ExternalActivity" }
        val filters = screen.all("intent-filter")
        assertEquals(listOf("SEND", "SEND_MULTIPLE", "GET_CONTENT", "VIEW"),
            filters.flatMap { names(it, "action") })
        // Never from a web page.
        assertFalse("BROWSABLE" in filters.flatMap { names(it, "category") })
        val view = filters.last().all("data")
        assertEquals(listOf("content", "file"),
            view.map { it.getAttribute("android:scheme") }.filter { it.isNotEmpty() })
        assertFalse(ANY in view.map { it.getAttribute("android:mimeType") })
    }

    @Test
    fun everyRequestHasItsOwnScreenAndLeavesNoneBehind() {
        val screen = manifest.all("activity")
            .single { it.getAttribute("android:name") == ".external.ExternalActivity" }
        assertEquals("always", screen.getAttribute("android:documentLaunchMode"))
        assertEquals("true", screen.getAttribute("android:autoRemoveFromRecents"))
        // Another launch mode would undo it.
        assertEquals("", screen.getAttribute("android:launchMode"))
    }

    @Test
    fun noInternet() {
        assertFalse(manifest.all("uses-permission")
            .filter { it.getAttribute("tools:node") != "remove" }
            .any { it.getAttribute("android:name").endsWith(".INTERNET") })
    }

    @Test
    fun onlySettingsFavouritesAndCollectionsAreBackedUp() {
        val wanted =
            setOf("sharedpref:settings.xml", "file:favourites.bin", "file:collections.bin",
                // Which suggestions were answered, as hashes. Searches are never backed up.
                "file:suggestions.bin")
        fun included(element: Element) = element.all("include")
            .map { "${it.getAttribute("domain")}:${it.getAttribute("path")}" }.toSet()
        val old = parse("src/main/res/xml/backup_rules.xml")
        assertEquals(wanted, included(old))
        val rules = parse("src/main/res/xml/data_extraction_rules.xml")
        for (way in listOf("cloud-backup", "device-transfer")) {
            assertEquals(way, wanted, included(rules.all(way).single()))
        }
        val application = manifest.all("application").single()
        assertTrue(application.getAttribute("android:fullBackupContent").endsWith("backup_rules"))
        assertTrue(application.getAttribute("android:dataExtractionRules")
            .endsWith("data_extraction_rules"))
    }
}
