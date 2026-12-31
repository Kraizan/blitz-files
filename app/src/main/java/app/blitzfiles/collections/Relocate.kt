package app.blitzfiles.collections

import app.blitzfiles.core.Bin
import app.blitzfiles.core.childPath
import app.blitzfiles.core.found
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.parentPath

private val IN_BIN = "/${Bin.NAME}/"

/**
 * Finds again what another app has moved: a file of the same name, size and time. [search] gives
 * the paths whose name matches, at most [most] times, and [stat] is as `statPaths`. A file found
 * in a new folder has its neighbours looked for there first, so that a folder of them moved
 * costs one search. Returns the new path of each found, by the key of its old one.
 */
fun findMoved(
    missing: List<Member>, most: Int,
    search: (name: ByteArray) -> List<ByteArray>,
    stat: (List<ByteArray>) -> LongArray?,
): Map<String, ByteArray> {
    // A folder's size says nothing, and an unknown one can't be matched.
    val wanted = missing.filter { !it.folder && it.size >= 0 }
    val found = LinkedHashMap<String, ByteArray>()
    val byFolder by lazy { wanted.groupBy { keyOf(parentPath(it.path)) } }
    fun same(member: Member, values: LongArray, i: Int) =
        values.found(i) && values[i * 2] == member.size && values[i * 2 + 1] == member.time
    var searches = 0
    for (member in wanted) {
        if (keyOf(member.path) in found) continue
        if (searches++ >= most) break
        val name = nameIn(member.path)
        val candidates = search(name).filter {
            !it.contentEquals(member.path) && nameIn(it).contentEquals(name) &&
                IN_BIN !in String(it, Charsets.UTF_8)
        }
        if (candidates.isEmpty()) continue
        val values = stat(candidates) ?: continue
        val at = candidates.indices.firstOrNull { same(member, values, it) } ?: continue
        found[keyOf(member.path)] = candidates[at]
        val to = parentPath(candidates[at])
        val others = byFolder.getValue(keyOf(parentPath(member.path)))
            .filter { keyOf(it.path) !in found }
        val guesses = others.map { childPath(to, nameIn(it.path)) }
        val there = stat(guesses) ?: continue
        others.forEachIndexed { i, other ->
            if (same(other, there, i)) found[keyOf(other.path)] = guesses[i]
        }
    }
    return found
}
