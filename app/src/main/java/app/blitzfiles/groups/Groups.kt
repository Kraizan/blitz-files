package app.blitzfiles.groups

import android.content.Context
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Work
import app.blitzfiles.documents.Documents
import app.blitzfiles.documents.NativeDocs
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

private const val FOUND = "groups.found"
private const val CHOICES = "groups.choices"
private const val HOME = "groups.home"
private const val HOME_VERSION = 1
private const val RULES = "groups.rules"
/**
 * Raised with every change to how the engine finds groups (`docs/groups.rs`), so that those found
 * by older rules are found again.
 */
private const val RULES_VERSION = 2
/** The groups found by themselves that home shows; saved searches come before them. */
private const val MOST_ON_HOME = 6

/** One place in home's row of groups. */
class HomeGroup(val key: String, val name: String, val count: Int, val saved: Boolean)

/**
 * The groups, kept in three small files in the app's private storage, which no backup takes:
 * what the engine found, what the user chose, and what home shows.
 */
object Groups {
    /** Told on the main thread that home's row differs. */
    var onChange: (() -> Unit)? = null

    private var choices: Choices? = null
    @Volatile
    private var shown: List<ShownGroup>? = null

    private fun file(context: Context, name: String) = File(context.noBackupFilesDir, name)

    /** One look at storage, to leave room for the row in the first frame. */
    fun onHome(context: Context) = file(context, HOME).exists()

    /** Home's row, read from its small file. Off the main thread. */
    fun home(context: Context): List<HomeGroup> = try {
        DataInputStream(file(context, HOME).inputStream().buffered()).use { input ->
            if (input.readInt() != HOME_VERSION) emptyList()
            else List(input.readInt()) {
                HomeGroup(input.readUTF(), input.readUTF(), input.readInt(), input.readBoolean())
            }
        }
    } catch (e: IOException) {
        emptyList()
    }

    /** Whether the documents or the rules have changed since the groups were last found. */
    fun behind(context: Context): Boolean {
        val found = file(context, FOUND)
        return !found.exists() || Documents.changedSince(context, found) || rules(context) != RULES_VERSION
    }

    /** The version of the rules that the groups on disk were found by, or 0. */
    private fun rules(context: Context) = try {
        file(context, RULES).readBytes().singleOrNull()?.toInt() ?: 0
    } catch (e: IOException) {
        0
    }

    /** What was found no longer holds, as when the text it was found by has gone. */
    fun forget(context: Context) {
        file(context, FOUND).delete()
    }

    /** Finds the groups again. On the thread of [app.blitzfiles.documents.Indexer]. */
    fun recompute(context: Context) {
        val start = Perf.now()
        Documents.open(context)
        // Outside the lock, so that opening a group never waits for this.
        val bytes = NativeDocs.groups(Documents.searching(context))
        synchronized(this) {
            if (write(file(context, FOUND)) { it.write(bytes) }) {
                write(file(context, RULES)) { it.write(RULES_VERSION) }
            }
            publish(context)
            Perf.log("groups ms=${Perf.ms(start)} count=${shown?.size ?: 0}")
        }
    }

    /** Every group, hidden ones too. Off the main thread. */
    @Synchronized
    fun all(context: Context): List<ShownGroup> {
        if (shown == null) publish(context)
        return shown.orEmpty()
    }

    fun group(context: Context, key: String) = all(context).firstOrNull { it.key == key }

    /** What is in memory, for a caller that mustn't wait; [all] fills it. */
    fun known(key: String): ShownGroup? = shown?.firstOrNull { it.key == key }

    @Synchronized
    fun saved(context: Context): List<SavedSearch> = choices(context).saved.toList()

    /** Changes what the user chose, and shows it. Off the main thread. */
    @Synchronized
    fun change(context: Context, edit: (Choices) -> Unit) {
        val choices = choices(context)
        // So that what is chosen about a group knows its files.
        all(context)
        edit(choices)
        publish(context)
    }

    private fun choices(context: Context): Choices = choices ?: (try {
        file(context, CHOICES).inputStream().buffered().use(Choices::read)
    } catch (e: Exception) {
        Choices()
    }).also { choices = it }

    private fun publish(context: Context) {
        val chosen = choices(context)
        val found = try {
            parseGroups(file(context, FOUND).readBytes())
        } catch (e: IOException) {
            emptyList()
        }
        val all = shownGroups(found, chosen)
        shown = all
        if (chosen.records.isNotEmpty() || chosen.saved.isNotEmpty()) {
            write(file(context, CHOICES), chosen::write)
        }
        val row = chosen.saved.map { HomeGroup(it.id, it.name, 0, true) } +
            all.filter { !it.hidden }.take(MOST_ON_HOME)
                .map { HomeGroup(it.key, it.name, it.members.size, false) }
        val home = file(context, HOME)
        if (row.isEmpty()) {
            if (home.delete()) Work.main.post { onChange?.invoke() }
            return
        }
        val old = if (home.exists()) home.readBytes() else null
        write(home) { stream ->
            val out = DataOutputStream(stream)
            out.writeInt(HOME_VERSION)
            out.writeInt(row.size)
            for (group in row) {
                out.writeUTF(group.key)
                out.writeUTF(group.name)
                out.writeInt(group.count)
                out.writeBoolean(group.saved)
            }
            out.flush()
        }
        if (old == null || !old.contentEquals(home.readBytes())) {
            Work.main.post { onChange?.invoke() }
        }
    }

    /** Whole or not at all. */
    private fun write(file: File, body: (OutputStream) -> Unit): Boolean {
        return try {
            val temporary = File(file.path + ".tmp")
            temporary.outputStream().use { stream ->
                val buffered = stream.buffered()
                body(buffered)
                buffered.flush()
                stream.fd.sync()
            }
            temporary.renameTo(file)
        } catch (e: IOException) {
            // Full storage: the old file stays.
            false
        }
    }
}
