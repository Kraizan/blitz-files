package app.blitzfiles.ops

import android.app.Activity
import android.text.format.Formatter
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Dates
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_FOLDER
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.walkFiles
import app.blitzfiles.design.About

/** How many names of several a sheet lists. */
private const val NAMED = 3

/** What a sheet shows at its top about the files it asks or tells about. */
class SheetSubjects(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
) {
    private val selection get() = Session.selection

    /** What a sheet about [items] shows at its top. */
    fun about(items: List<Picked>): About {
        val one = items.singleOrNull()
        if (one == null) {
            val folders = items.map { it.folder }
            val size = Formatter.formatShortFileSize(activity, selection.bytes)
            val title = activity.resources.getQuantityString(
                if (folders.any { it }) R.plurals.items_selected else R.plurals.files_selected,
                items.size, items.size)
            return About(if (folders.all { it }) ICON_FOLDER else ICON_FILE, title,
                views.line.text.toString().takeIf { selection.active } ?: size, count = items.size)
        }
        val size = if (one.folder) null else one.size
        return about(one.path, one.folder, size)
    }

    fun about(path: ByteArray, folder: Boolean, bytes: Long?): About {
        val name = String(nameIn(path), Charsets.UTF_8)
        val kind = if (folder) ICON_FOLDER else iconFor(name)
        val full = String(path, Charsets.UTF_8)
        val picture = full.takeIf {
            (kind == ICON_IMAGE || kind == ICON_VIDEO) && it.toByteArray().contentEquals(path)
        }
        return About(kind, name,
            bytes?.takeIf { it >= 0 }?.let { Formatter.formatShortFileSize(activity, it) }, picture,
            later = { dateOf(path) })
    }

    /** When [path] was last changed, or null. Blocking. */
    private fun dateOf(path: ByteArray): String? {
        val values = LongArray(2) { -1 }
        NativeCore.statEntries(root, packList(listOf(path)), 0, 1, values)
        return if (values[1] >= 0) Dates().day(values[1]) else null
    }

    /** A sheet's top for several items. */
    /** A sheet's top for several items. */
    fun counted(folders: List<Boolean>, bytes: Long?) = About(
        if (folders.all { it }) ICON_FOLDER else ICON_FILE, activity.resources.counted(folders),
        bytes?.let { Formatter.formatShortFileSize(activity, it) }, count = folders.size)

    /** A sheet's top for what is in the recycle bin, whose sizes aren't known. */
    fun aboutBin(items: List<TrashItem>): About {
        val one = items.singleOrNull()
        
        // The bytes it takes, all the way down.
        val total = { stopped: () -> Boolean ->
            var sum = 0L
            val paths = items.map { it.storedAt }
            val values = LongArray(paths.size * 2) { -1 }
            NativeCore.statEntries(root, packList(paths), 0, paths.size, values)
            items.forEachIndexed { i, item ->
                if (item.kind != TrashKind.FOLDER) sum += maxOf(0, values[i * 2])
                else walkFiles(paths[i], stopped) { _, length -> sum += length }
            }
            Formatter.formatShortFileSize(activity, sum)
        }
        if (one == null) {
            val named = items.take(NAMED).joinToString(", ") { String(it.name(), Charsets.UTF_8) }
            return About(if (items.all { it.kind == TrashKind.FOLDER }) ICON_FOLDER else ICON_FILE,
                if (items.size > NAMED) "$named\u2026" else named, count = items.size, later = total)
        }
        val name = String(one.name(), Charsets.UTF_8)
        return About(if (one.kind == TrashKind.FOLDER) ICON_FOLDER else iconFor(name), name,
            later = total)
    }
}
