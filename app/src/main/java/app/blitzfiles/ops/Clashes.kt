package app.blitzfiles.ops

import app.blitzfiles.core.Volumes
import android.app.Activity
import android.text.format.Formatter
import androidx.annotation.StringRes
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Dates
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.childPath
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.parentPath
import app.blitzfiles.design.About
import app.blitzfiles.design.Choice

/** What has the names that are taken: files only, a folder among them, or one to merge into. */
enum class There { FILES, FOLDER, MERGEABLE }

/** Names already taken where something is to go: finding them, and asking what to do. */
class Clashes(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
) {
    private val dialogs get() = views.sheets

    fun lowercaseNames(dir: ByteArray): Set<String>? = entries(dir)?.keys

    /** The names in [dir], each with whether it is a folder; null if it can't be read. */
    fun entries(dir: ByteArray): Map<String, Boolean>? {
        val list = PackedList(NativeCore.listDir(dir, NativeCore.FLAG_SHOW_HIDDEN))
        if (list.error != 0) return null
        return (0 until list.count).associateTo(HashMap()) {
            String(list.entry(it), Charsets.UTF_8).lowercase() to
                (list.type(it) == PackedList.DIRECTORY)
        }
    }

    /** Blocking. */
    fun isFolder(path: ByteArray) =
        PackedList(NativeCore.listDir(path, NativeCore.FLAG_SHOW_HIDDEN)).error == 0

    /** Without clashes, goes ahead with Skip, so that nothing appearing later is replaced. */
    fun ask(
        clashes: Int, subject: About, existing: String?, folder: String?, there: There = There.FILES,
        go: (Conflict) -> Unit,
    ) {
        if (clashes == 0) return go(Conflict.SKIP)
        fun choice(@StringRes label: Int, conflict: Conflict, filled: Boolean = false) =
            Choice(activity.getString(label), filled = filled) { go(conflict) }
        val title = activity.resources.getQuantityString(R.plurals.clashes, clashes, clashes)
        // One file under one name: the file heads the sheet, and what is there is described.
        val one = clashes == 1 && subject.count == 0 && existing != null
        // With several, the title has the number: under it goes where they are.
        val about = if (clashes == 1 || folder == null) subject else About(subject.kind,
            activity.getString(R.string.in_folder, folder), count = subject.count)
        val note = activity.getString(when (there) {
            There.FILES -> R.string.replace_note
            There.FOLDER -> R.string.replace_folder_note
            There.MERGEABLE -> R.string.merge_note
        })
        val choices = mutableListOf(
            choice(R.string.skip, Conflict.SKIP),
            choice(R.string.replace, Conflict.REPLACE),
            choice(R.string.keep_both, Conflict.KEEP_BOTH, filled = there != There.MERGEABLE))
        // The suggested one comes last: nearest the thumb where they stand under each other.
        if (there == There.MERGEABLE) {
            choices += Choice(activity.getString(R.string.merge), filled = true) {
                askInside(subject, go)
            }
        }
        dialogs.ask(title, about, (if (one) "$existing " else "") + note,
            *choices.toTypedArray(), aboutFirst = one)
    }

    /** Made up front, for every file with a taken name, however deep. */
    private fun askInside(subject: About, go: (Conflict) -> Unit) {
        fun choice(@StringRes label: Int, conflict: Conflict, filled: Boolean = false) =
            Choice(activity.getString(label), filled = filled) { go(conflict) }
        dialogs.ask(activity.getString(R.string.merge_files_title), subject,
            activity.getString(R.string.merge_files_note),
            choice(R.string.skip, Conflict.MERGE_SKIP),
            choice(R.string.replace, Conflict.MERGE_REPLACE),
            choice(R.string.keep_both, Conflict.MERGE_KEEP_BOTH, filled = true))
    }

    fun folderName(dir: ByteArray) =
        if (dir.contentEquals(root)) activity.getString(R.string.internal_storage)
        else Volumes.at(dir)?.label ?: String(nameIn(dir), Charsets.UTF_8)

    /** What already has the name that [target] would take, or null. Blocking. */
    fun describeExisting(target: ByteArray): String? {
        val values = LongArray(2) { -1 }
        NativeCore.statEntries(root, packList(listOf(target)), 0, 1, values)
        if (values[1] < 0) return null
        val folder = folderName(parentPath(target))
        val day = Dates().day(values[1])
        // A folder's own length says nothing.
        val list = PackedList(NativeCore.listDir(target, NativeCore.FLAG_SHOW_HIDDEN))
        return if (list.error == 0) activity.getString(R.string.has_folder, folder, day)
        else activity.getString(R.string.has_file, folder,
            Formatter.formatShortFileSize(activity, values[0]), day)
    }

    /**
     * How many restored items would land on a taken name. [places] holds where each was, or null
     * for one that goes into [dest]. Blocking.
     */
    fun restoreClashes(
        places: List<ByteArray?>, names: List<ByteArray>, dest: ByteArray?,
    ): List<ByteArray> {
        val targets = places.mapIndexed { i, place -> place ?: childPath(dest!!, names[i]) }
        val values = LongArray(targets.size * 2) { -1 }
        NativeCore.statEntries(root, packList(targets), 0, targets.size, values)
        val seen = HashSet<String>()
        return targets.filterIndexed { i, _ ->
            val exists = values[i * 2] >= 0 || values[i * 2 + 1] >= 0
            // Two items may be going to the same name.
            !seen.add(String(targets[i], Charsets.UTF_8).lowercase()) || exists
        }
    }
}
