package app.blitzfiles.collections

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

private const val VERSION = 1
/** Where the filters of a saved search name the automatic group it looked inside. */
private const val GROUP_PART = 10

/**
 * The saved searches of the file that held what was chosen about the automatic groups, in the
 * order they had. All else in it was about those groups. None if it doesn't read.
 */
fun oldSearches(from: InputStream): List<FileCollection> = try {
    val input = DataInputStream(from)
    fun skipStrings() = repeat(input.readInt()) { input.readUTF() }
    if (input.readInt() != VERSION) emptyList() else {
        repeat(input.readInt()) {
            repeat(3) { input.readUTF() }
            input.readBoolean()
            input.readUTF()
            skipStrings()
            skipStrings()
            input.readLong()
        }
        List(input.readInt()) {
            val id = input.readUTF()
            val name = input.readUTF()
            val query = input.readUTF()
            val search = SavedSearch(query, withoutGroup(input.readUTF()))
            FileCollection(id, name, it < MOST_ON_HOME, 0, search)
        }
    }
} catch (e: IOException) {
    emptyList()
}

/** The group it looked inside is no more. */
private fun withoutGroup(filters: String): String {
    val parts = filters.split('\u0000').toMutableList()
    if (parts.size > GROUP_PART) parts[GROUP_PART] = ""
    return parts.joinToString("\u0000")
}
