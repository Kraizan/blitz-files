package app.blitzfiles.collections

import android.content.Context
import app.blitzfiles.BuildConfig
import app.blitzfiles.NativeCore
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.Work
import app.blitzfiles.core.found
import app.blitzfiles.core.packList
import app.blitzfiles.core.statPaths
import app.blitzfiles.core.writeWhole
import app.blitzfiles.documents.Documents
import app.blitzfiles.documents.NativeDocs
import app.blitzfiles.external.Modes
import app.blitzfiles.search.SearchFilters
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val ANSWERS = "suggestions.bin"
private const val SHOWN = "suggestions.home"
private const val SHOWN_VERSION = 1
private const val SEARCHES = "searches.bin"
/** Collections are told apart by one byte to the engine. */
private const val MOST_COMPARED = 256

/** What accepting did, to undo it. */
class Accepted(
    val suggestion: Suggestion, val answer: Answer, val collection: String,
    /** The files it added to a collection that was there before; null if it made one. */
    val added: List<ByteArray>?,
)

/**
 * The suggested collections. They are worked out behind everything else and kept in a small
 * file, which is what home shows. Nothing is made or changed until one is accepted. The answers
 * are backed up with the collections; the searches and the suggestions themselves never are.
 * Safe on any thread; all but [home] and [all] wait for storage.
 */
object Suggestions {
    /** What was worked out last, and from what. */
    @Volatile
    var all = emptyList<Suggestion>()
        private set
    private var stamp = ""
    private var loaded = false
    private var answers: Answers? = null

    private fun today() = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())

    fun home() = onHome(all, today())

    private fun answersFile(context: Context) = File(context.filesDir, ANSWERS)
    private fun shownFile(context: Context) = File(context.noBackupFilesDir, SHOWN)
    private fun searchesFile(context: Context) = File(context.noBackupFilesDir, SEARCHES)

    /** Reads what was worked out before, once. Small: the start waits for it. */
    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            DataInputStream(shownFile(context).inputStream().buffered()).use { input ->
                if (input.readInt() != SHOWN_VERSION) return
                stamp = input.readUTF()
                all = List(input.readInt()) {
                    val source = Source.entries[input.readInt()]
                    val target = input.readUTF()
                    val name = input.readUTF()
                    val days = input.readInt()
                    val lastDay = input.readLong()
                    val files = List(input.readInt()) {
                        val path = ByteArray(input.readInt()).also(input::readFully)
                        SuggestedFile(path, input.readLong(), input.readLong())
                    }
                    Suggestion(source, target, name, files, days, lastDay)
                }
            }
        } catch (e: IOException) {
            stamp = ""
        } catch (e: IndexOutOfBoundsException) {
            stamp = ""
        }
    }

    private fun keep(context: Context) {
        writeWhole(shownFile(context)) { stream ->
            val out = DataOutputStream(stream)
            out.writeInt(SHOWN_VERSION)
            out.writeUTF(stamp)
            out.writeInt(all.size)
            for (suggestion in all) {
                out.writeInt(suggestion.source.ordinal)
                out.writeUTF(suggestion.target)
                out.writeUTF(suggestion.name)
                out.writeInt(suggestion.days)
                out.writeLong(suggestion.lastDay)
                out.writeInt(suggestion.files.size)
                for (file in suggestion.files) {
                    out.writeInt(file.path.size)
                    out.write(file.path)
                    out.writeLong(file.size)
                    out.writeLong(file.time)
                }
            }
        }
    }

    private fun answers(context: Context) = answers ?: Answers().also { read ->
        val file = answersFile(context)
        if (file.exists()) {
            val whole = try {
                DataInputStream(file.inputStream().buffered()).use(read::read)
            } catch (e: IOException) {
                false
            }
            // Set aside, as the collections are.
            if (!whole) file.copyTo(File(file.path + ".damaged"), overwrite = true)
        }
        answers = read
    }

    private fun keepAnswers(context: Context) {
        val read = answers(context)
        if (!read.changed) return
        val bytes = ByteArrayOutputStream()
        read.write(DataOutputStream(bytes))
        if (writeWhole(answersFile(context), sync = true) { bytes.writeTo(it) }) {
            read.changed = false
        }
    }

    /** Home has shown [shown] today. */
    fun seen(context: Context, shown: List<Suggestion>) = synchronized(this) {
        if (shownOn(shown, today())) keep(context)
    }

    private fun history(context: Context) = SearchHistory().also { history ->
        try {
            DataInputStream(searchesFile(context).inputStream().buffered()).use(history::read)
        } catch (e: IOException) {
            // None yet.
        }
    }

    /** The user has made use of the results of [query]. */
    fun searched(context: Context, query: String) {
        val app = context.applicationContext
        Work.collections.execute {
            val history = history(app)
            if (!history.record(query, System.currentTimeMillis())) return@execute
            writeWhole(searchesFile(app)) { history.write(DataOutputStream(it)) }
            later(app)
        }
    }

    /** [refresh], in its turn. */
    fun later(context: Context) {
        val app = context.applicationContext
        Work.documents.execute { refresh(app) }
    }

    /**
     * Works the suggestions out again if what they come from has changed. On the documents
     * thread.
     */
    fun refresh(context: Context) {
        if (Modes.active) return
        load(context)
        val documents = Documents.searching(context)
        val from = listOf(File(context.noBackupFilesDir, "docs/docs.dir"),
            File(context.filesDir, "collections.bin"), searchesFile(context))
            .joinToString { "${it.length()}:${it.lastModified()}" } + documents
        if (from == stamp) return
        val start = Perf.now()
        val collections = Collections.read(context) { list ->
            list.all.map { collection ->
                FileCollection(collection.id, collection.name, false, 0, collection.search)
                    .also { it.members.addAll(collection.members.filter { m -> m.present }) }
            }
        }
        val proposals = ArrayList<Suggestion>()
        if (documents) proposals += ofDocuments(context, collections.filter { it.search == null })
        proposals += ofSearches(context, collections)
        synchronized(this) {
            val read = answers(context)
            all = read.choose(proposals, all)
            stamp = from
            keepAnswers(context)
            keep(context)
        }
        if (BuildConfig.DEBUG) {
            val counts = Source.entries.joinToString(" ") { source ->
                "${source.name.lowercase()}=${all.count { it.source == source }}"
            }
            Perf.log("suggestions ms=${Perf.ms(start)} $counts")
        }
    }

    /** [paths] as they are on storage now, leaving out what isn't there. */
    private fun files(paths: List<ByteArray>): List<SuggestedFile> {
        val values = statPaths(paths) ?: return emptyList()
        return paths.indices.filter { values.found(it) }
            .map { SuggestedFile(paths[it], values[it * 2], values[it * 2 + 1]) }
    }

    private fun ofDocuments(context: Context, own: List<FileCollection>): List<Suggestion> {
        Documents.open(context)
        val compared = own.take(MOST_COMPARED)
        val members = compared.flatMapIndexed { at, collection ->
            collection.members.map { it.path to at.toByte() }
        }
        val found = ByteBuffer.wrap(NativeDocs.suggest(packList(members.map { it.first },
            ByteArray(members.size) { members[it].second }))).order(ByteOrder.LITTLE_ENDIAN)
        if (found.remaining() < 4) return emptyList()
        fun bytes() = ByteArray(found.getInt()).also { found.get(it) }
        return List(found.getInt()) {
            val into = compared.getOrNull(found.getInt())
            val name = String(bytes(), Charsets.UTF_8)
            val list = PackedList(bytes())
            val files = files(List(list.count, list::entry))
            if (into == null) Suggestion(Source.SERIES, "", name, files)
            else Suggestion(Source.ADD, into.id, into.name, files)
        }
    }

    private fun ofSearches(context: Context, collections: List<FileCollection>): List<Suggestion> {
        val saved = collections.mapNotNullTo(HashSet()) { it.search?.let { s -> searchKey(s.query) } }
        return history(context).repeated(System.currentTimeMillis())
            .filter { searchKey(it.query) !in saved }
            .mapNotNull { searched ->
                // No search is newer than this one, so that none cancels it.
                val hits = PackedList(NativeCore.indexSearch(
                    searched.query.toByteArray(), MOST_SEARCH_FILES + 1, Int.MAX_VALUE))
                if (hits.count > MOST_SEARCH_FILES) return@mapNotNull null
                val show = Prefs.hidden(context)
                val files = files((0 until maxOf(0, hits.count))
                    .filter { hits.type(it) != PackedList.DIRECTORY }.map(hits::entry)
                    .filter { show || !String(it, Charsets.UTF_8).contains("/.") })
                Suggestion(Source.SEARCH, searched.query, searched.query, files)
                    .takeIf { files.size >= FEWEST_SUGGESTED }
            }
    }

    /** The files of [suggestion] that are still there, as they are now. Blocking. */
    fun there(suggestion: Suggestion) = files(suggestion.files.map { it.path })

    /** Those of [all] with their files that are still there, and enough of them. Blocking. */
    fun present(context: Context, of: List<Suggestion> = all): List<Suggestion> {
        load(context)
        return of.filter { suggestion ->
            files(suggestion.files.map { it.path }).size >= FEWEST_SUGGESTED
        }
    }

    private fun drop(context: Context, suggestion: Suggestion, rejected: Boolean): Answer =
        synchronized(this) {
            val read = answers(context)
            val answer = read.add(suggestion, rejected)
            // By what is now answered, not by which object: [all] may have been worked out
            // again since this one was offered.
            all = read.choose(all, all)
            keepAnswers(context)
            keep(context)
            answer
        }

    fun reject(context: Context, suggestion: Suggestion) = drop(context, suggestion, true)

    private fun restore(context: Context, suggestion: Suggestion, answer: Answer) =
        synchronized(this) {
            answers(context).remove(answer)
            if (all.none { it === suggestion }) all = listOf(suggestion) + all
            keepAnswers(context)
            keep(context)
        }

    fun undoReject(context: Context, suggestion: Suggestion, answer: Answer) =
        restore(context, suggestion, answer)

    /**
     * Makes the collection of the [chosen] files, or adds them to it. [name] is for a series.
     * Null if it couldn't be. The whole suggestion is answered, so what was left out of
     * [chosen] is not offered again.
     */
    fun accept(
        context: Context, suggestion: Suggestion, name: String, chosen: List<SuggestedFile>,
    ): Accepted? {
        // A search with files left out can't be saved as the search: it would find them.
        val saved = suggestion.source == Source.SEARCH && chosen.size == suggestion.files.size
        val members = if (saved) emptyList()
            else Collections.members(chosen.map { it.path }, emptySet())
        if (!saved && members.isEmpty()) return null
        val now = System.currentTimeMillis()
        var added: List<ByteArray>? = null
        val collection = Collections.change(context) { list ->
            when (suggestion.source) {
                Source.ADD -> list.get(suggestion.target)
                    ?.also { added = list.add(it.id, members, now) }
                Source.SERIES -> list.create(UUID.randomUUID().toString(), name, now)
                    ?.also { list.add(it.id, members, now) }
                Source.SEARCH -> list.create(UUID.randomUUID().toString(), name, now,
                    if (saved) SavedSearch(suggestion.target, SearchFilters.NONE.save()) else null)
                    ?.also { if (!saved) list.add(it.id, members, now) }
            }
        } ?: return null
        return Accepted(suggestion, drop(context, suggestion, false), collection.id, added)
    }

    fun undoAccept(context: Context, accepted: Accepted) {
        Collections.change(context) { list ->
            val added = accepted.added
            if (added == null) list.delete(accepted.collection)
            else list.remove(accepted.collection, added)
        }
        restore(context, accepted.suggestion, accepted.answer)
    }
}
