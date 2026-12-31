package app.blitzfiles.favourites

import android.content.Context
import app.blitzfiles.core.Work
import app.blitzfiles.core.found
import app.blitzfiles.core.outsideTestRoot
import app.blitzfiles.core.statPaths
import app.blitzfiles.core.writeWhole
import app.blitzfiles.ops.Outcome
import app.blitzfiles.ops.Plan
import app.blitzfiles.ops.followOperation
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

private const val FILE_NAME = "favourites.bin"

/** The favourites of the process, kept beside home's saved numbers. Safe on any thread. */
object Favourites {
    private val list = FavouriteList()
    private var loaded = false

    /** Backed up, with the settings: see res/xml/backup_rules.xml. */
    private fun file(context: Context): File {
        val file = File(context.filesDir, FILE_NAME)
        // Where it was before backups took it.
        if (!file.exists()) File(context.noBackupFilesDir, FILE_NAME).renameTo(file)
        return file
    }

    private fun allowed(path: ByteArray): Boolean {
        val chars = String(path, Charsets.UTF_8).toCharArray()
        return !outsideTestRoot(chars, chars.size)
    }

    /** Reads the small file, once. Home's numbers are read with it, ahead of the first frame. */
    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            DataInputStream(file(context).inputStream().buffered()).use(list::read)
        } catch (e: IOException) {
            // None yet, or cut short: what could be read stays.
        }
    }

    @Synchronized
    private fun save(context: Context) {
        // What couldn't be written is kept until the process ends.
        writeWhole(file(context)) { list.write(DataOutputStream(it)) }
    }

    private fun saveSoon(context: Context) {
        val app = context.applicationContext
        Work.home.execute { save(app) }
    }

    /** Those to show: the ones that were there when last looked at. */
    @Synchronized
    fun shown(): List<Favourite> = list.all.filter { it.present && allowed(it.path) }

    @Synchronized
    fun has(path: ByteArray) = list.has(path)

    fun add(context: Context, items: List<Pair<ByteArray, Boolean>>) {
        load(context)
        synchronized(this) {
            for ((path, folder) in items) if (allowed(path)) list.add(path, folder)
        }
        saveSoon(context)
    }

    fun remove(context: Context, paths: List<ByteArray>) {
        load(context)
        synchronized(this) { paths.forEach(list::remove) }
        saveSoon(context)
    }

    /** An operation of the app's own has ended: favourites follow what it renamed and moved. */
    fun follow(context: Context, plan: Plan, outcomes: List<Outcome>) {
        load(context)
        var changed = false
        synchronized(this) {
            if (list.all.isEmpty()) return
            changed = followOperation(plan, outcomes, list::moved) { path, inBin ->
                list.present(path, !inBin)
            }
        }
        if (changed) save(context)
    }

    /** Looks off the main thread for which are there, and calls [onChange] if that changed. */
    fun check(context: Context, onChange: () -> Unit) {
        val app = context.applicationContext
        Work.home.execute {
            load(app)
            val all = synchronized(this) { list.all }
            if (all.isEmpty()) return@execute
            val values = statPaths(all.map { it.path }) ?: return@execute
            val there = HashSet<Favourite>()
            all.forEachIndexed { i, favourite -> if (values.found(i)) there.add(favourite) }
            val looked = all.toHashSet()
            // What was added or moved meanwhile is left as it is.
            val changed = synchronized(this) {
                list.mark { if (it in looked) it in there else it.present }
            }
            if (!changed) return@execute
            save(app)
            Work.main.post(onChange)
        }
    }
}
