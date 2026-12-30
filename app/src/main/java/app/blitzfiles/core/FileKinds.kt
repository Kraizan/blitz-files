package app.blitzfiles.core


// The kinds of file. Each has one tone, the same wherever it shows.
const val ICON_FOLDER = 0
const val ICON_FILE = 1
const val ICON_AUDIO = 2
const val ICON_IMAGE = 3
const val ICON_VIDEO = 4
const val ICON_DOCUMENT = 5
const val ICON_APK = 6
const val ICON_ARCHIVE = 7
const val ICON_PDF = 8
const val ICON_SHEET = 9
const val ICON_KINDS = 10

/** Every extension with a kind of its own. The engine has its own table; a test holds them equal. */
val EXTENSIONS: Map<Int, List<String>> = mapOf(
    ICON_AUDIO to listOf("mp3", "wav", "aac", "flac", "m4a", "ogg", "opus"),
    ICON_IMAGE to listOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp"),
    ICON_VIDEO to listOf("mp4", "mkv", "webm", "avi", "mov", "3gp"),
    ICON_PDF to listOf("pdf"),
    ICON_SHEET to listOf("xls", "xlsx", "csv", "ods"),
    ICON_DOCUMENT to listOf("doc", "docx", "txt", "ppt", "pptx", "odt", "md"),
    ICON_APK to listOf("apk"),
    ICON_ARCHIVE to listOf("zip", "rar", "7z", "tar", "gz"),
)

/** How a text file reads. */
enum class TextGroup { PROSE, LOG, CODE, DATA, CSV, TSV }

/** Every ending that opens as text inside Blitz, whatever its icon. */
val TEXT_EXTENSIONS: Map<TextGroup, List<String>> = mapOf(
    TextGroup.PROSE to listOf("txt", "md", "markdown", "srt", "vtt"),
    TextGroup.LOG to listOf("log"),
    TextGroup.CODE to listOf("kt", "kts", "java", "py", "js", "mjs", "jsx", "ts", "tsx", "html",
        "htm", "css", "scss", "sh", "bash", "zsh", "bat", "ps1", "c", "cpp", "cc", "h", "hpp", "rs",
        "go", "sql", "gradle", "rb", "php", "swift", "cs", "dart", "lua", "pl"),
    TextGroup.DATA to listOf("json", "jsonl", "xml", "yaml", "yml", "ini", "conf", "cfg", "toml",
        "properties", "env", "plist"),
    TextGroup.CSV to listOf("csv"),
    TextGroup.TSV to listOf("tsv"),
)

private val KINDS = HashMap<String, Int>().apply {
    EXTENSIONS.forEach { (kind, extensions) -> extensions.forEach { put(it, kind) } }
}

fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

fun iconFor(name: String): Int = KINDS[extensionOf(name)] ?: ICON_FILE

/** How the names of [kind]'s files end. */
fun endings(kind: Int): Array<String> = EXTENSIONS.getValue(kind).map { ".$it" }.toTypedArray()

/** The letters that mark a file: its extension, if it has one of at most four letters or digits. */
fun markText(name: String): String? {
    val dot = name.lastIndexOf('.')
    val length = name.length - dot - 1
    if (dot <= 0 || length !in 1..4) return null
    for (i in dot + 1 until name.length) {
        val c = name[i]
        if (c.code >= 128 || !c.isLetterOrDigit()) return null
    }
    return name.substring(dot + 1).uppercase(java.util.Locale.ROOT)
}
