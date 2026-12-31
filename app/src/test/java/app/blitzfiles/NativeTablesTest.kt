package app.blitzfiles

import app.blitzfiles.core.ARRANGE_FOLDERS_FIRST
import app.blitzfiles.core.ARRANGE_FOLDER_SIZES
import app.blitzfiles.core.ARRANGE_UNSORTED
import app.blitzfiles.core.Bin
import app.blitzfiles.core.EXTENSIONS
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_ARCHIVE
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_SHEET
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.SORT_DATE
import app.blitzfiles.core.SORT_NAME
import app.blitzfiles.core.SORT_SIZE
import app.blitzfiles.core.SORT_TYPE
import app.blitzfiles.ops.Conflict
import app.blitzfiles.ops.SkipReason
import app.blitzfiles.ops.TAG_DONE
import app.blitzfiles.ops.TAG_FAILED
import app.blitzfiles.ops.TAG_PARTIAL
import app.blitzfiles.ops.TAG_SKIPPED
import app.blitzfiles.ops.TAG_UNCONFIRMED
import app.blitzfiles.ops.TrashKind
import app.blitzfiles.search.Kind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** What Kotlin and Rust each have to write down for themselves says the same on both sides. */
class NativeTablesTest {
    private fun rust(path: String) = File("../native/$path").readText()

    /** The numbers given to names starting [prefix] as `const NAME: type = n;`. */
    private fun constants(source: String, prefix: String) =
        Regex("""const ($prefix\w*): \w+ = (\d+);""").findAll(source)
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }

    @Test
    fun archiveErrorsAreTheSame() {
        val kotlin = File("src/main/java/app/blitzfiles/archive/ArchiveList.kt").readText()
        val expected = constants(rust("ops/src/archive/mod.rs").replace("i32", "Int"), "E_")
        assertEquals(8, expected.size)
        assertEquals(expected, Regex("""const val (E_\w+) = (\d+)""").findAll(kotlin)
            .associate { it.groupValues[1] to it.groupValues[2].toInt() })
    }

    @Test
    fun documentStatusesAreTheSame() {
        val kotlin = File("src/main/java/app/blitzfiles/documents/NativeDocs.kt").readText()
        val rust = constants(rust("core/src/docs/mod.rs"), "")
        val ours = Regex("""const val (\w+) = (\d+)""").findAll(kotlin)
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(4, ours.size)
        ours.forEach { (name, value) -> assertEquals(name, rust[name], value) }
    }

    /** The text between the braces that open after [start]. */
    private fun block(source: String, start: String): String {
        val from = source.indexOf('{', source.indexOf(start).also { check(it >= 0) { start } })
        var depth = 0
        for (i in from until source.length) {
            if (source[i] == '{') depth++
            else if (source[i] == '}' && --depth == 0) return source.substring(from + 1, i)
        }
        error(start)
    }

    private fun pascal(name: String) =
        name.split('_').joinToString("") { it.lowercase().replaceFirstChar(Char::uppercase) }

    private val index = rust("core/src/index.rs")
    private val types = constants(index, "TYPE_")

    @Test
    fun extensionsMeanTheSameKinds() {
        val engine = Regex("""((?:b"\w+"[\s|]*)+)=>\s*([A-Z_ |]+),""")
            .findAll(block(index, "fn type_of"))
            .flatMap { arm ->
                val bits = arm.groupValues[2].split('|').sumOf { types.getValue(it.trim()) }
                Regex("\"(\\w+)\"").findAll(arm.groupValues[1]).map { it.groupValues[1] to bits }
            }.toMap()
        val document = types.getValue("TYPE_DOCUMENT")
        val bits = mapOf(
            ICON_AUDIO to types.getValue("TYPE_AUDIO"),
            ICON_IMAGE to types.getValue("TYPE_IMAGE"),
            ICON_VIDEO to types.getValue("TYPE_VIDEO"),
            ICON_PDF to (document or types.getValue("TYPE_PDF")),
            ICON_SHEET to (document or types.getValue("TYPE_SHEET")),
            ICON_DOCUMENT to document,
            ICON_APK to types.getValue("TYPE_APP"),
            ICON_ARCHIVE to types.getValue("TYPE_ARCHIVE"),
        )
        val app = EXTENSIONS
            .flatMap { (kind, list) -> list.map { it to bits.getValue(kind) } }.toMap()
        assertEquals(engine, app)
    }

    @Test
    fun filterKindsAreTheEnginesTypes() {
        val names = mapOf(Kind.PDF to "PDF", Kind.IMAGES to "IMAGE", Kind.VIDEOS to "VIDEO",
            Kind.DOCUMENTS to "DOCUMENT", Kind.SHEETS to "SHEET", Kind.AUDIO to "AUDIO",
            Kind.APPS to "APP", Kind.FOLDERS to "FOLDER", Kind.ARCHIVES to "ARCHIVE")
        assertEquals(types, Kind.entries.associate { "TYPE_${names.getValue(it)}" to it.bit })
    }

    @Test
    fun flagsSortsAndEntryTypesMatch() {
        assertEquals(constants(rust("src/lib.rs"), "FLAG_"),
            mapOf("FLAG_SHOW_HIDDEN" to NativeCore.FLAG_SHOW_HIDDEN))
        assertEquals(constants(rust("core/src/sort.rs"), "BY_"), mapOf("BY_NAME" to SORT_NAME,
            "BY_DATE" to SORT_DATE, "BY_SIZE" to SORT_SIZE, "BY_TYPE" to SORT_TYPE))
        val sort = rust("core/src/sort.rs")
        assertEquals(constants(sort, "FOLDERS_FIRST") + constants(sort, "FOLDER_SIZES") +
            constants(sort, "UNSORTED"), mapOf("FOLDERS_FIRST" to ARRANGE_FOLDERS_FIRST,
            "FOLDER_SIZES" to ARRANGE_FOLDER_SIZES, "UNSORTED" to ARRANGE_UNSORTED))
        assertEquals(true, "Directory = ${PackedList.DIRECTORY}," in
            block(rust("core/src/packed.rs"), "enum EntryType"))
    }

    @Test
    fun resultCodesMatch() {
        val ops = rust("src/ops.rs")
        assertEquals(constants(ops, "TAG_"), mapOf("TAG_DONE" to TAG_DONE,
            "TAG_PARTIAL" to TAG_PARTIAL, "TAG_UNCONFIRMED" to TAG_UNCONFIRMED,
            "TAG_SKIPPED" to TAG_SKIPPED, "TAG_FAILED" to TAG_FAILED))

        val reasons = Regex("""SkipReason::(\w+)(?:\(_\))? => (\d+),""").findAll(block(ops, "fn reason_code"))
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        // The last is the JNI layer's own.
        assertEquals(
            reasons + ("InsideReplaced" to constants(ops, "HOLDS_SOURCE").values.single()),
            SkipReason.entries.associate { pascal(it.name) to it.ordinal })

        val conflicts = Regex("""(\d+) => Ok\(Conflict::(\w+)\)""")
            .findAll(block(ops, "fn conflict("))
            .associate { it.groupValues[2] to it.groupValues[1].toInt() }
        assertEquals(conflicts, Conflict.entries.associate { pascal(it.name) to it.ordinal })

        val kinds = Regex("""Kind::(\w+) => (\d+),""").findAll(block(ops, "fn encode_trash"))
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(kinds, TrashKind.entries.associate { pascal(it.name) to it.ordinal })
    }

    @Test
    fun theRecycleBinHasOneName() {
        assertEquals(true, "const BIN_NAME: &str = \"${Bin.NAME}\";" in rust("core/src/lib.rs"))
        assertEquals(true, "const OLD_BIN_NAME: &str = \"${Bin.OLD_NAME}\";" in rust("core/src/lib.rs"))
    }
}
