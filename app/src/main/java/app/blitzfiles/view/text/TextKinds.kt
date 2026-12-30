package app.blitzfiles.view.text

import app.blitzfiles.core.TEXT_EXTENSIONS
import app.blitzfiles.core.extensionOf

/** How a kind of text file is shown. */
enum class TextKind(val mono: Boolean, val numbered: Boolean, val shape: Int) {
    PROSE(false, false, NativeText.SHAPE_LINES),
    LOG(true, false, NativeText.SHAPE_LINES),
    CODE(true, true, NativeText.SHAPE_LINES),
    DATA(true, true, NativeText.SHAPE_LINES),
    /** A table, or data where it doesn't read as one. */
    CSV(true, true, NativeText.SHAPE_CSV),
    TSV(true, true, NativeText.SHAPE_TSV),
}

private val BY_EXTENSION = HashMap<String, TextKind>().apply {
    TEXT_EXTENSIONS.forEach { (group, extensions) ->
        val kind = TextKind.valueOf(group.name)
        extensions.forEach { put(it, kind) }
    }
}

fun textKind(name: String): TextKind? = BY_EXTENSION[extensionOf(name)]

/** Whether the file called [name] opens in [TextContentView]. */
fun isText(name: String): Boolean = textKind(name) != null
