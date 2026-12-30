package app.blitzfiles.ops

import app.blitzfiles.volumes.choosePlace
import app.blitzfiles.core.Volumes
import android.annotation.SuppressLint
import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Work
import app.blitzfiles.core.childPath
import app.blitzfiles.core.isWithin
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.packList
import app.blitzfiles.core.parentPath
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.iconButton
import app.blitzfiles.design.pressSlant

/** The longest name the line under the title gives whole. */
private const val LINE_NAME = 18

/** What the storage was found to hold where the items are to go. */
private class Destined(
    /** The names taken there, or null if it can't be read. */
    val taken: Set<String>?,
    val bytes: Long,
    val clashes: Int,
    val existing: String?,
    val folder: String,
)

/** Copy, move and restore to a folder: choosing it, and asking about names already taken there. */
class DestinationPicker(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val clashes: Clashes,
    private val subjects: SheetSubjects,
) {
    lateinit var actions: Actions
    lateinit var browser: Browser

    private val dialogs get() = views.sheets

    /** The destination is being checked for names that exist. */
    private var preparing = false

    fun start(kind: OpKind) {
        val items = Session.selection.all()
        val pick = Pick(kind, items.map { it.path }, items.map { nameIn(it.path) },
            items.map { it.folder })
        actions.selection.clearSelection()
        Session.pick = pick
        browser.beginPick()
        actions.render()
    }

    /** Chooses where ZIP files, or [inner] of one, are extracted to. */
    fun extractTo(
        zips: List<ByteArray>, inner: List<ByteArray>, innerFolders: List<Boolean>,
        secret: ByteArray?,
    ) {
        val pick = Pick(OpKind.EXTRACT, zips, zips.map(::nameIn), zips.map { false },
            inner = inner, secret = secret, innerFolders = innerFolders)
        actions.selection.clearSelection()
        Session.pick = pick
        browser.beginPick()
        actions.render()
    }

    /** What is being placed, for the line under the title, or null while nothing is. */
    fun pickLine(): String? {
        val pick = Session.pick ?: return null
        if (pick.sources.size > 1) {
            return activity.resources.getQuantityString(when (pick.kind) {
                OpKind.MOVE -> R.plurals.moving_items
                OpKind.EXTRACT -> R.plurals.zip_files
                OpKind.RESTORE -> R.plurals.restoring_items
                else -> R.plurals.copying_items
            }, pick.sources.size, pick.sources.size)
        }
        var name = String(pick.names[0], Charsets.UTF_8)
        // The line shares its row with the path.
        if (name.length > LINE_NAME) {
            var head = LINE_NAME / 2 - 1
            var tail = name.length - LINE_NAME / 2
            if (Character.isLowSurrogate(name[head])) head--
            if (Character.isLowSurrogate(name[tail])) tail++
            name = name.substring(0, head) + "\u2026" + name.substring(tail)
        }
        return activity.getString(when (pick.kind) {
            OpKind.MOVE -> R.string.moving_item
            OpKind.RESTORE -> R.string.restoring_item
            OpKind.EXTRACT -> R.string.extracting_item
            else -> R.string.copying_item
        }, name)
    }

    fun cancelPick() {
        val pick = Session.pick ?: return
        Session.pick = null
        actions.naming.cancelNaming()
        dialogs.dismiss()
        if (pick.kind == OpKind.RESTORE) browser.goHome()
        browser.pickEnded()
        actions.render()
    }

    /** Why the items can't go to [dest], or null if they can. */
    private fun refusal(pick: Pick, dest: ByteArray?): String? {
        if (dest == null) return activity.getString(R.string.choose_folder)
        // Out of a bin is one rename, on the bin's own storage.
        if (pick.kind == OpKind.RESTORE) {
            val volume = Volumes.of(dest)?.path
            return if (pick.held.all { Volumes.of(it)?.path == volume }) null
            else activity.getString(R.string.restore_other_storage)
        }
        if (pick.kind == OpKind.EXTRACT) return null
        for (i in pick.sources.indices) {
            if (pick.folders[i] && isWithin(dest, pick.sources[i])) {
                return activity.getString(
                    if (pick.kind == OpKind.MOVE) R.string.move_into_itself
                    else R.string.copy_into_itself)
            }
        }
        if (pick.kind == OpKind.MOVE && pick.sources.all { parentPath(it).contentEquals(dest) }) {
            return activity.getString(R.string.already_here)
        }
        return null
    }

    private var pickBar: LinearLayout? = null
    private lateinit var pickReason: TextView
    private lateinit var pickButton: Button
    private lateinit var places: View
    private var pressedDest: ByteArray? = null

    /** The dock's bar while [pick] is looking for its folder, brought up to date. */
    fun bar(pick: Pick): View {
        val bar = pickBar ?: makeBar()
        val dest = browser.destination()
        val why = refusal(pick, dest)
        val label = activity.getString(when (pick.kind) {
            OpKind.MOVE -> R.string.move_here
            OpKind.RESTORE -> R.string.restore_here
            OpKind.EXTRACT -> R.string.zip_extract_here
            else -> R.string.copy_here
        })
        if (pickButton.text.toString() != label) pickButton.text = label
        places.visibility = if (Volumes.list.isEmpty()) View.GONE else View.VISIBLE
        showUsable(why == null)
        pickReason.visibility = if (why == null) View.GONE else View.VISIBLE
        if (why != null && pickReason.text.toString() != why) pickReason.text = why
        return bar
    }

    private fun showUsable(usable: Boolean) {
        if (pickButton.isEnabled == usable && pickButton.background is Slant) return
        pickButton.isEnabled = usable
        pickButton.setTextColor(activity.getColor(
            if (usable) R.color.on_strong else R.color.ink_soft))
        val cut = activity.dp(Style.FIELD_CUT).toFloat()
        pickButton.background =
            Slant(activity.getColor(if (usable) R.color.strong else R.color.off), cut, cut)
        pickButton.foreground = activity.pressSlant(cut, cut)
    }

    private fun makeBar(): LinearLayout = LinearLayout(activity).also { bar ->
        bar.orientation = LinearLayout.VERTICAL
        // TalkBack announces it as it appears.
        bar.accessibilityPaneTitle = activity.getString(R.string.choose_destination)
        pickReason = TextView(activity).apply {
            textSize = Style.DETAIL
            setTextColor(activity.getColor(R.color.ink_soft))
            setPadding(0, 0, 0, activity.dp(Space.TIGHT))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        bar.addView(pickReason)
        val row = LinearLayout(activity)
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        val size = activity.dp(Space.TOUCH)
        row.addView(
            activity.iconButton(R.drawable.ic_close, R.string.cancel, ::cancelPick), size, size)
        row.addView(activity.iconButton(R.drawable.ic_new_folder, R.string.new_folder) {
            if (!dialogs.showing) actions.naming.newFolder()
        }, size, size)
        places = activity.iconButton(R.drawable.ic_storage, R.string.choose_storage) {
            if (!dialogs.showing) choosePlace(activity, views, root, browser::openFolder)
        }
        row.addView(places, size, size)
        pickButton = makeButton()
        row.addView(pickButton, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = activity.dp(Frame.FIELD_GAP)
            marginEnd = activity.dp(Space.EDGE - Frame.DOCK_END)
        })
        bar.addView(row)
        pickBar = bar
    }

    // The touch listener only notes what was on screen; the click is the button's own.
    @SuppressLint("ClickableViewAccessibility")
    private fun makeButton(): Button = activity.textButton("", Look.FILLED) {
        // What was on screen when the finger went down, not what has arrived since.
        val armed = pressedDest
        pressedDest = null
        if (armed == null || armed.contentEquals(browser.destination())) confirmPick()
    }.apply {
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                pressedDest = browser.destination()
            }
            false
        }
        // As high as the search field whose place it takes, and in from the page's edge.
        minHeight = activity.dp(Frame.FIELD_HIGH)
        minimumHeight = activity.dp(Frame.FIELD_HIGH)
    }

    private fun confirmPick() {
        val pick = Session.pick ?: return
        val dest = browser.destination() ?: return
        if (preparing || dialogs.showing || refusal(pick, dest) != null) return
        if (Operations.running != null) return views.say(R.string.busy)
        // A new folder is made for it, so no name can be in the way.
        if (pick.kind == OpKind.EXTRACT) {
            val plan = Plan(pick.kind, pick.sources, pick.names, pick.folders, dest = dest,
                inner = pick.inner, innerFolders = pick.innerFolders, secret = pick.secret)
            if (actions.results.run(plan)) {
                Session.pick = null
                browser.pickEnded()
                actions.render()
            }
            return
        }
        preparing = true
        Work.stat.execute {
            val found = look(pick, dest)
            Work.main.post {
                preparing = false
                // The user may have cancelled or moved on meanwhile.
                if (activity.isDestroyed || Session.pick !== pick ||
                    !dest.contentEquals(browser.destination())) return@post
                if (found.taken == null) return@post views.say(R.string.cannot_open_folder)
                ask(pick, dest, found)
            }
        }
    }

    /** What [dest] holds that the items of [pick] would meet. Blocking. */
    private fun look(pick: Pick, dest: ByteArray): Destined {
        val taken = clashes.lowercaseNames(dest)?.toHashSet()
        var count = 0
        var first: ByteArray? = null
        // For the sheet that asks: folders' contents are not counted.
        val values = LongArray(pick.sources.size * 2) { -1 }
        NativeCore.statEntries(root, packList(pick.sources), 0, pick.sources.size, values)
        val bytes = pick.sources.indices.sumOf {
            if (pick.folders[it]) 0L else maxOf(0L, values[it * 2])
        }
        if (pick.kind == OpKind.RESTORE) {
            val found = clashes.restoreClashes(pick.places, pick.names, dest)
            count = found.size
            first = found.firstOrNull()
        } else if (taken != null) {
            for (i in pick.sources.indices) {
                // Already there: nothing to replace.
                if (pick.kind == OpKind.MOVE && parentPath(pick.sources[i]).contentEquals(dest)) {
                    continue
                }
                // Two of the items may also share a name.
                if (!taken.add(String(pick.names[i], Charsets.UTF_8).lowercase())) {
                    count++
                    if (first == null) first = childPath(dest, pick.names[i])
                }
            }
        }
        val existing = first.takeIf { count == 1 }?.let(clashes::describeExisting)
        return Destined(taken, bytes, count, existing, clashes.folderName(dest))
    }

    /** Asks about the names taken, if any, and starts. */
    private fun ask(pick: Pick, dest: ByteArray, found: Destined) {
        val one = pick.sources.size == 1
        val subject = if (pick.kind == OpKind.RESTORE) subjects.counted(pick.folders, null)
            else if (one) subjects.about(
                pick.sources[0], pick.folders[0], found.bytes.takeIf { !pick.folders[0] })
            else subjects.counted(pick.folders, found.bytes.takeIf { pick.folders.none { it } })
        clashes.ask(found.clashes, subject, found.existing, found.folder) { conflict ->
            val plan = Plan(pick.kind, pick.sources, pick.names, pick.folders,
                dest = dest, toDest = pick.places.map { it == null }, conflict = conflict)
            if (Session.pick === pick && actions.results.run(plan)) {
                Session.pick = null
                if (pick.kind == OpKind.RESTORE) browser.goHome()
                browser.pickEnded()
                actions.render()
            }
        }
    }
}
