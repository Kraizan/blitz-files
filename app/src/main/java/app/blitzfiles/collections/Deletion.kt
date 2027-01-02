package app.blitzfiles.collections

import app.blitzfiles.core.keyOf
import app.blitzfiles.core.parentPath

/** A file or folder that deleting collections with their files would move to the recycle bin. */
class Doomed(val path: ByteArray, val folder: Boolean)

/** What deleting collections with their files would take. Needs no Android. */
class Deletion(
    /** Each once, and nothing that is inside a folder going too. */
    val files: List<Doomed>,
    /** How many of [files] a saved search found. */
    val searched: Int,
    /** A saved search couldn't be run: what it holds isn't known, so no file is to go. */
    val unlisted: Boolean,
    /** How many of [files] another collection, one that stays, also has or has something of. */
    val shared: Int = 0,
)

/**
 * [members] are the files and folders of the collections that have their own, and [searches] what
 * each saved search found, null for one that couldn't be run. [others] gives what the collections
 * that stay hold, and is asked only if there are files to go.
 */
fun deletion(
    members: List<Doomed>, searches: List<List<Doomed>?>, others: () -> List<Doomed> = ::emptyList,
): Deletion {
    if (searches.any { it == null }) return Deletion(emptyList(), 0, unlisted = true)
    val found = searches.flatMap { it.orEmpty() }
    val all = members + found
    val folders = all.filter { it.folder }.mapTo(HashSet()) { keyOf(it.path) }
    fun inside(path: ByteArray) = above(path).any { keyOf(it) in folders }
    val seen = HashSet<String>()
    val files = all.filter { seen.add(keyOf(it.path)) && !inside(it.path) }
    val searched = found.mapTo(HashSet()) { keyOf(it.path) }
    val kept = if (files.isEmpty()) emptyList() else others()
    return Deletion(files, files.count { keyOf(it.path) in searched }, unlisted = false,
        shared = shared(files, kept))
}

/** The folders [path] is in, nearest first. */
private fun above(path: ByteArray): Sequence<ByteArray> =
    generateSequence(path) { at -> parentPath(at).takeIf { it.isNotEmpty() && it.size < at.size } }
        .drop(1)

/** How many of [files] are in [kept], are inside a folder there, or hold something there. */
private fun shared(files: List<Doomed>, kept: List<Doomed>): Int {
    if (kept.isEmpty()) return 0
    val paths = kept.mapTo(HashSet()) { keyOf(it.path) }
    val folders = kept.filter { it.folder }.mapTo(HashSet()) { keyOf(it.path) }
    val holding = kept.flatMapTo(HashSet()) { other -> above(other.path).map(::keyOf).toList() }
    return files.count { file ->
        val key = keyOf(file.path)
        key in paths || file.folder && key in holding || above(file.path).any { keyOf(it) in folders }
    }
}
