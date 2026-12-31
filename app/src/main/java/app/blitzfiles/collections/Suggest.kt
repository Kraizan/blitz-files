package app.blitzfiles.collections

import app.blitzfiles.core.nameIn
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/*
 * The rules of suggested collections: what may be offered, what was turned down, and which
 * searches are repeated. Needs no Android.
 */

/** The fewest files of a suggestion. */
const val FEWEST_SUGGESTED = 3
/** The most a repeated search may find and still be offered. */
const val MOST_SEARCH_FILES = 50
/** Home holds this many suggestions. */
const val SUGGESTIONS_ON_HOME = 3
/** Days a suggestion is shown on home without an answer, after which it is only in the list. */
private const val HOME_DAYS = 7
private const val MOST_SUGGESTIONS = 20
/** After this many additions to one collection are turned down, no more are offered to it. */
private const val MOST_ADDITIONS_REFUSED = 2

/** Where a suggestion comes from. The order is the one in which they are offered. */
enum class Source { ADD, SERIES, SEARCH }

class SuggestedFile(val path: ByteArray, val size: Long, val time: Long)

/**
 * [target] is the collection's id for an addition, the query as typed for a search, and empty
 * for a series. [name] is the collection's or the search's; a series may have none.
 */
class Suggestion(
    val source: Source, val target: String, val name: String, val files: List<SuggestedFile>,
    /** The days home has shown it, and the last of them. */
    var days: Int = 0, var lastDay: Long = 0,
) {
    /** What an answer to it is kept under. */
    val key get() = when (source) {
        Source.ADD -> target
        Source.SERIES -> ""
        Source.SEARCH -> hash(searchKey(target)).toString()
    }

    fun with(next: List<SuggestedFile>) = Suggestion(source, target, name, next, days, lastDay)
}

/** A search whatever its case, spacing, punctuation and order of words. */
fun searchKey(query: String) =
    Normalizer.normalize(query, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        .split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }.sorted()
        .joinToString(" ")

private fun hash(value: String, bytes: ByteArray = ByteArray(0)): Long {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(value.toByteArray())
    digest.update(bytes)
    var out = 0L
    digest.digest().take(8).forEach { out = out shl 8 or (it.toLong() and 0xff) }
    return out
}

/**
 * What a file is known again by: where it is; its size and time, which a move and a rename keep;
 * and its name and size, which another copy of it has.
 */
private fun marks(file: SuggestedFile) = longArrayOf(
    hash("p", file.path), hash("t${file.size}:${file.time}"), hash("n${file.size}:", nameIn(file.path)),
)

private fun overlap(of: List<SuggestedFile>, with: List<SuggestedFile>): Int {
    val paths = with.mapTo(HashSet()) { String(it.path, Charsets.ISO_8859_1) }
    return of.count { String(it.path, Charsets.ISO_8859_1) in paths }
}

/**
 * A suggestion that has had its answer, so that it isn't made again. Only hashes are kept, of
 * the files and of the search: no name, path or query.
 */
class Answer(
    val source: Source, val key: String, val rejected: Boolean,
    val marks: HashSet<Long> = HashSet(), var files: Int = 0,
) {
    fun covers(file: SuggestedFile) = marks(file).any { it in marks }

    /** Takes in [next], so that it follows files that are added, renamed and moved. */
    fun absorb(next: List<SuggestedFile>): Boolean {
        var changed = false
        for (file in next) {
            if (!covers(file)) files++
            for (mark in marks(file)) if (marks.add(mark)) changed = true
        }
        return changed
    }
}

/** Every answer there has been. */
class Answers {
    val all = ArrayList<Answer>()
    /** What is kept differs from what was last written. */
    var changed = false

    fun add(suggestion: Suggestion, rejected: Boolean): Answer {
        val answer = Answer(suggestion.source, suggestion.key, rejected)
        answer.absorb(suggestion.files)
        all.add(answer)
        changed = true
        return answer
    }

    fun remove(answer: Answer) {
        if (all.remove(answer)) changed = true
    }

    /** What of [suggestion] may be offered; null if nothing. */
    fun admit(suggestion: Suggestion): Suggestion? {
        var files = suggestion.files
        val key = suggestion.key
        when (suggestion.source) {
            Source.SEARCH -> all.firstOrNull { it.source == Source.SEARCH && it.key == key }?.let {
                if (it.absorb(files)) changed = true
                return null
            }
            Source.ADD -> {
                val own = all.filter { it.source == Source.ADD && it.key == key }
                if (own.count { it.rejected } >= MOST_ADDITIONS_REFUSED) return null
                // A file that was turned down for a collection is never offered to it again.
                for (answer in own) {
                    val had = files.filter(answer::covers)
                    if (answer.absorb(had)) changed = true
                    files = files - had.toSet()
                }
            }
            Source.SERIES -> {}
        }
        if (files.size < FEWEST_SUGGESTED) return null
        for (answer in all) {
            if (suggestion.source == Source.ADD && answer.source == Source.ADD) continue
            // A series grows and shrinks: it is the same one while half of the smaller of the
            // two is shared. From another source, half of what is offered has to be.
            val series = answer.source == Source.SERIES && suggestion.source == Source.SERIES
            val covered = files.count(answer::covers)
            val against = if (series) minOf(files.size, answer.files) else files.size
            if (covered < 2 || covered * 2 < against) continue
            if (series && answer.absorb(files)) changed = true
            return null
        }
        return suggestion.with(files)
    }

    /**
     * What of [proposals] is offered: the admitted ones, none with mostly the files of one
     * before it, each keeping the days that its like in [before] had.
     */
    fun choose(proposals: List<Suggestion>, before: List<Suggestion>): List<Suggestion> {
        val kept = ArrayList<Suggestion>()
        for (proposal in proposals.sortedBy { it.source }) {
            val next = admit(proposal) ?: continue
            if (kept.any { overlap(next.files, it.files) * 2 >= next.files.size }) continue
            before.firstOrNull {
                it.source == next.source && it.key == next.key &&
                    overlap(next.files, it.files) * 2 >= next.files.size
            }?.let {
                next.days = it.days
                next.lastDay = it.lastDay
            }
            kept.add(next)
            if (kept.size == MOST_SUGGESTIONS) break
        }
        return kept
    }

    fun write(out: DataOutputStream) {
        out.writeInt(ANSWERS_MAGIC)
        out.writeInt(all.size)
        for (answer in all) {
            out.writeByte(answer.source.ordinal)
            out.writeUTF(answer.key)
            out.writeBoolean(answer.rejected)
            out.writeInt(answer.files)
            out.writeInt(answer.marks.size)
            answer.marks.forEach(out::writeLong)
        }
    }

    /** False if it is damaged: the answers read whole before that are kept. */
    fun read(input: DataInputStream): Boolean {
        all.clear()
        return try {
            if (input.readInt() != ANSWERS_MAGIC) return false
            repeat(input.readInt()) {
                val source = Source.entries.getOrNull(input.readByte().toInt()) ?: return false
                val answer = Answer(source, input.readUTF(), input.readBoolean(),
                    files = input.readInt())
                repeat(input.readInt()) { answer.marks.add(input.readLong()) }
                all.add(answer)
            }
            true
        } catch (e: IOException) {
            false
        }
    }
}

private const val ANSWERS_MAGIC = 0x53414e31

/** Home's suggestions, of [all], on day [today]. */
fun onHome(all: List<Suggestion>, today: Long) =
    all.filter { it.days < HOME_DAYS || it.lastDay == today }.take(SUGGESTIONS_ON_HOME)

/** Home has shown these on day [today]. True if that is news. */
fun shownOn(shown: List<Suggestion>, today: Long): Boolean {
    var changed = false
    for (suggestion in shown) {
        if (suggestion.lastDay == today) continue
        suggestion.days++
        suggestion.lastDay = today
        changed = true
    }
    return changed
}

/** How often a search has been made before it is offered to be saved. */
private const val REPEATS = 3
/** The same search within this is one time: coming back to its results is not another. */
private const val APART_MS = 10 * 60_000L
private const val FORGOTTEN_MS = 90 * 24 * 60 * 60_000L
private const val MOST_REMEMBERED = 100
private const val SHORTEST_QUERY = 3
private const val LONGEST_QUERY = 200

class Searched(val query: String, val times: Int, val last: Long)

/** The searches the user has made use of lately. */
class SearchHistory {
    private val all = LinkedHashMap<String, Searched>()

    /** True if it counted. */
    fun record(query: String, now: Long): Boolean {
        val key = searchKey(query)
        if (key.length < SHORTEST_QUERY || query.length > LONGEST_QUERY) return false
        all.values.removeAll { now - it.last > FORGOTTEN_MS }
        val had = all[key]
        if (had != null && now - had.last in 0 until APART_MS) return false
        all[key] = Searched(query.trim(), (had?.times ?: 0) + 1, now)
        while (all.size > MOST_REMEMBERED) all.remove(all.entries.minBy { it.value.last }.key)
        return true
    }

    fun repeated(now: Long) =
        all.values.filter { it.times >= REPEATS && now - it.last <= FORGOTTEN_MS }

    fun write(out: DataOutputStream) {
        out.writeInt(all.size)
        for (one in all.values) {
            out.writeUTF(one.query)
            out.writeInt(one.times)
            out.writeLong(one.last)
        }
    }

    fun read(input: DataInputStream) {
        all.clear()
        try {
            repeat(input.readInt()) {
                val one = Searched(input.readUTF(), input.readInt(), input.readLong())
                all[searchKey(one.query)] = one
            }
        } catch (e: IOException) {
            // What was read whole is kept.
        }
    }
}
