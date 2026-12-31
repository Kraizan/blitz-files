package app.blitzfiles.archive

import android.app.Activity
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.NativeOps
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Work
import app.blitzfiles.core.childPath
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.parentPath
import app.blitzfiles.design.SheetItem
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.ops.ActionButton
import app.blitzfiles.ops.ActionRow
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.ops.Look
import app.blitzfiles.ops.OpKind
import app.blitzfiles.ops.Picked
import app.blitzfiles.ops.Plan
import app.blitzfiles.ops.Session
import app.blitzfiles.ops.textButton
import java.io.File
import java.security.MessageDigest

/** The most the copies of files opened from archives keep, the newest aside. */
private const val COPIES_KEPT = 100L shl 20
/** How long opening may take before it says so, ms. */
private const val SLOW_MS = 300L
private const val TICK_MS = 100L
/** The room inside a sheet at each side, dp. */
private const val SHEET_SIDE = 20
/** ECANCELED, as Android numbers it. */
private const val CANCELLED = 125
private const val ENOSPC = 28

/** What can be done with archives: ZIP, RAR and 7z. Made when first needed. Main thread only. */
class ArchiveActions(
    private val activity: Activity,
    private val views: BrowserViews,
    private val actions: Actions,
    private val files: FileActions,
) {
    private val browser get() = actions.selection.browser
    private var opening = false

    // Looking at one file

    /** Entry [i] of a folder in an archive: a copy in the cache, opened as any file is. */
    fun open(listing: Listing, i: Int) {
        val inside = listing.archive ?: return
        val name = listing.list.entry(i)
        val inner = inside.path(name)
        val locked = inside.isLocked(name)
        val size = listing.size(i)
        val origin = CopyOrigin(inside.zip, inner, locked)
        val known = Unlocked[inside.zip]
        if (!locked) copy(origin, name, size, null)
        else if (known != null) copy(origin, name, size, known)
        else actions.naming.password { copy(origin, name, size, it) }
    }

    /**
     * Says why the archive just tapped or walked into has no list: [error] is one of the archive
     * codes. An encrypted list asks for its password and opens [dir] with it.
     */
    fun cannotList(dir: ByteArray, error: Int) {
        val failure = listFailure ?: return
        if (error == E_PASSWORD || error == E_WRONG_PASSWORD) {
            Unlocked.forget(failure.zip)
            // Once the folder that stays is back on screen.
            Work.main.post {
                if (activity.isDestroyed) return@post
                actions.naming.password(error == E_WRONG_PASSWORD) {
                    Unlocked[failure.zip] = it
                    browser.openFolder(dir)
                }
            }
        } else if (error == E_VOLUME && failure.missing.isNotEmpty()) {
            sayMissing(failure.missing)
        } else {
            archiveError(error)?.let { say(activity.getString(it)) }
        }
    }

    private fun say(words: String) = views.say(words.replaceFirstChar { it.uppercase() })

    private fun sayMissing(part: String) = say(activity.getString(R.string.zip_part_named, part))

    /** Extracts, beside its archive, the file that the viewer shows a copy of. */
    fun extractCopied(origin: CopyOrigin) =
        extract(listOf(origin.zip), listOf(origin.inner), listOf(false), false, origin.locked)

    private fun copy(origin: CopyOrigin, name: ByteArray, size: Long, password: ByteArray?) {
        if (opening) return
        opening = true
        val job = NativeOps.jobStart()
        var done = false
        var sheet = false
        var closed = false
        val values = LongArray(4)
        val line = TextView(activity).apply {
            textSize = Style.DETAIL
            setTextColor(activity.getColor(R.color.ink_soft))
        }
        val slow = object : Runnable {
            override fun run() {
                if (done) return
                NativeOps.jobProgress(job, values)
                val percent = if (values[1] > 0) (values[0] * 100 / values[1]).toInt() else 0
                line.text = activity.getString(R.string.zip_opening, percent)
                if (!sheet && !views.sheetShown) {
                    sheet = true
                    showOpening(String(name, Charsets.UTF_8), line) {
                        closed = true
                        if (!done) NativeOps.jobCancel(job)
                    }
                }
                Work.main.postDelayed(this, TICK_MS)
            }
        }
        Work.main.postDelayed(slow, SLOW_MS)
        Thread({
            val (result, out) = extractCopy(job, origin.zip, origin.inner, name, size, password)
            Work.main.post {
                done = true
                opening = false
                Work.main.removeCallbacks(slow)
                NativeOps.jobEnd(job)
                if (activity.isDestroyed) return@post
                if (sheet && !closed) views.hideSheet()
                when (result) {
                    0 -> {
                        rememberCopy(out, origin)
                        files.open(out.path.toByteArray())
                    }
                    CANCELLED -> {}
                    E_PASSWORD, E_WRONG_PASSWORD -> actions.naming.password(result == E_WRONG_PASSWORD) {
                        copy(origin, name, size, it)
                    }
                    else -> views.say(activity.getString(archiveError(result)
                        ?: if (result == ENOSPC) R.string.zip_no_space else R.string.cannot_open_file)
                        .replaceFirstChar { it.uppercase() })
                }
            }
        }, "blitz-zip").start()
    }

    private fun showOpening(name: String, line: TextView, cancel: () -> Unit) {
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val side = activity.dp(SHEET_SIDE)
            setPadding(side, side, side, side)
            addView(TextView(activity).apply {
                text = name
                textSize = Style.BODY
                typeface = Style.BOLD
                setTextColor(activity.getColor(R.color.ink))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(0, 0, 0, activity.dp(Space.TITLE_LINE))
            })
            addView(line)
            addView(activity.textButton(activity.getString(R.string.cancel), Look.TONAL) { views.hideSheet() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(Space.MID) })
        }
        views.sheets.custom(name, column, cancel)
    }

    /** Off the main thread. */
    private fun extractCopy(
        job: Long, zip: ByteArray, inner: ByteArray, name: ByteArray, size: Long, password: ByteArray?,
    ): Pair<Int, File> {
        val source = File(String(zip, Charsets.UTF_8))
        val digest = MessageDigest.getInstance("SHA-1")
        for (part in listOf(zip, inner, "${source.length()} ${source.lastModified()}".toByteArray())) {
            digest.update(part)
            digest.update(0)
        }
        val folder = File(copiesDir(activity), digest.digest().joinToString("") { "%02x".format(it) })
        val out = File(folder, String(name, Charsets.UTF_8))
        // A locked file is asked for again each time.
        if (password == null && out.isFile && out.length() == size) {
            folder.setLastModified(System.currentTimeMillis())
            return 0 to out
        }
        trim(folder)
        folder.mkdirs()
        val result = NativeArchive.extractToFile(
            job, zip, inner, out.path.toByteArray(), password ?: ByteArray(0))
        if (result != 0) folder.delete()
        return result to out
    }

    /** Drops the oldest copies until the rest fit. */
    private fun trim(keep: File) {
        var total = 0L
        copiesDir(activity).listFiles()?.sortedByDescending { it.lastModified() }?.forEach { folder ->
            total += folder.listFiles()?.sumOf { it.length() } ?: 0
            if (total > COPIES_KEPT && folder != keep) folder.deleteRecursively()
        }
    }

    // Extracting

    /** The dock's actions on what is selected inside an archive. */
    fun bar(): View = actionBar ?: ActionRow(activity).also { bar ->
        fun add(icon: Int, label: Int, pick: Boolean) = bar.addView(
            ActionButton(activity, icon, activity.getString(label)) {
                val listing = actions.selection.pane.adapter.listing
                val inside = listing.archive
                if (inside != null && !views.sheetShown && actions.selection.selecting) {
                    val chosen = Session.selection.all()
                    val locked = chosen.any { inside.isLocked(nameIn(it.path)) }
                    extract(listOf(inside.zip), chosen.map { inside.path(nameIn(it.path)) },
                        chosen.map { it.folder }, pick, locked)
                }
            })
        add(R.drawable.ic_copy, R.string.zip_extract_here, false)
        add(R.drawable.ic_move, R.string.zip_extract_to, true)
        actionBar = bar
    }

    private var actionBar: ActionRow? = null

    private fun item(label: Int, icon: Int, action: () -> Unit) =
        SheetItem(activity.getString(label), icon = icon) {
            views.hideSheet()
            action()
        }

    /** For the menu, while an archive is on screen: all of it. */
    fun menuItems(): List<SheetItem> {
        val inside = browser.folder?.archive ?: return emptyList()
        val locked = inside.anyLocked()
        return listOf(
            item(R.string.zip_extract_here, R.drawable.ic_copy) {
                extract(listOf(inside.zip), emptyList(), emptyList(), false, locked)
            },
            item(R.string.zip_extract_to, R.drawable.ic_move) {
                extract(listOf(inside.zip), emptyList(), emptyList(), true, locked)
            })
    }

    /** For the selection's More: extracting, if all are ZIP files, and compressing. */
    fun moreItems(selected: List<Picked>): List<SheetItem> {
        val items = ArrayList<SheetItem>()
        val paths = selected.map { it.path }
        if (selected.all { !it.folder && isArchiveName(it.path) }) {
            // The parts of one split archive are extracted once.
            val archives = paths.filter { path ->
                val first = firstPart(path)
                first == null || paths.none { it.contentEquals(first) }
            }
            items += item(R.string.zip_extract_here, R.drawable.ic_copy) { extract(archives, emptyList(), emptyList(), false, null) }
            items += item(R.string.zip_extract_to, R.drawable.ic_move) { extract(archives, emptyList(), emptyList(), true, null) }
        }
        items += item(R.string.zip_compress, R.drawable.ic_new_folder) { compress(selected) }
        return items
    }

    /** [locked] null: not known yet, and looked up. */
    private fun extract(
        zips: List<ByteArray>, chosen: List<ByteArray>, chosenFolders: List<Boolean>, pick: Boolean,
        locked: Boolean?,
    ) {
        if (locked == null) {
            Work.stat.execute {
                // A folder is marked locked if anything under it is.
                val read = zips.map { readArchive(it, ByteArray(0)) }
                val any = read.any { contents -> contents.children.any { it.locked } }
                val missing = read.singleOrNull()?.missing.orEmpty()
                Work.main.post {
                    if (activity.isDestroyed) return@post
                    if (missing.isNotEmpty()) sayMissing(missing)
                    else extract(zips, chosen, chosenFolders, pick, any)
                }
            }
            return
        }
        fun go(password: ByteArray?) {
            if (pick) {
                actions.picker.extractTo(zips, chosen, chosenFolders, password)
                // Nothing can be put inside an archive: start beside it.
                if (browser.folder?.archive != null) {
                    browser.navigate(parentPath(zips[0]), tapped = null, restore = true)
                }
            } else {
                val plan = Plan(OpKind.EXTRACT, zips, zips.map(::nameIn), zips.map { false },
                    inner = chosen, innerFolders = chosenFolders, secret = password)
                if (actions.results.run(plan)) actions.selection.clearSelection()
            }
        }
        // One whose list had to be unlocked is not asked about again.
        val known = zips.singleOrNull()?.let { Unlocked[it] }
        if (known != null) go(known) else if (locked) actions.naming.password(done = ::go) else go(null)
    }

    // Compressing

    private fun compress(selected: List<Picked>) {
        val paths = selected.map { it.path }
        // Beside the items: in search results, beside the first.
        val dest = browser.folder?.dir?.takeIf { !actions.selection.search.searching }
            ?: parentPath(paths[0])
        val one = String(nameIn(if (paths.size == 1) paths[0] else dest), Charsets.UTF_8)
        val dot = one.lastIndexOf('.')
        val stem = if (paths.size == 1 && !selected[0].folder && dot > 0) one.substring(0, dot) else one
        val whole = if (stem.isEmpty()) activity.getString(R.string.zip_default_name) else stem
        actions.naming.newFile(R.string.zip_compress, "$whole.zip", whole.length, R.string.create, dest) {
            val name = it.toByteArray()
            val plan = Plan(OpKind.COMPRESS, paths, paths.map(::nameIn), selected.map { s -> s.folder },
                dest = dest, name = name)
            if (actions.results.run(plan)) actions.selection.clearSelection()
        }
    }
}
