package app.blitzfiles.cleanup

import android.app.Activity
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Work
import app.blitzfiles.core.packList
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.design.Choice
import app.blitzfiles.design.MessageAction
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressSlant
import app.blitzfiles.home.Category
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Finished
import app.blitzfiles.ops.OpKind
import app.blitzfiles.ops.Outcome
import app.blitzfiles.ops.Plan
import app.blitzfiles.ops.Session

/**
 * "Free up space" in one activity: its screen over the place it was opened from, its lists, and
 * what is offered after deleting from them. Made when first needed. Main thread only.
 */
class Cleanup(
    private val activity: Activity,
    private val views: BrowserViews,
    private val actions: Actions,
    private val browser: Browser,
) {
    private var screen: CleanupScreen? = null

    private val listener: () -> Unit = { redraw() }

    init {
        CleanupStore.onChange = listener
    }

    private val inList get() = Category.at(browser.target)?.cleanup == true

    /** Whether the screen itself is what is being looked at. */
    val showing get() = CleanupStore.open && browser.target.contentEquals(CleanupStore.origin) &&
        !browser.returning

    /** Whether Back is for this: leaving the screen, or one of its lists. */
    val handlesBack get() = CleanupStore.open && (showing || inList)

    fun open() {
        if (inList) {
            if (CleanupStore.open) return back()
            // A list left over from a process that has ended.
            browser.goHome()
        }
        CleanupStore.open(browser.target, activity.applicationContext)
        screen = null
        actions.topBar.update()
    }

    fun back() {
        if (showing) {
            CleanupStore.close()
            actions.topBar.update()
        } else {
            browser.navigate(CleanupStore.origin, tapped = null, restore = true)
        }
    }

    /** What is to cover the list or home, or null. Going elsewhere closes it. */
    fun overlay(): View? {
        if (!CleanupStore.open) return null
        if (!showing) {
            // A folder being chosen to copy or move to is not going elsewhere.
            // Nor is a file's folder that was looked into, which Back returns from.
            if (!inList && Session.pick == null && !browser.returning) CleanupStore.close()
            return null
        }
        val shown = screen ?: CleanupScreen(activity, { browser.openFolder(it.place) },
            actions.bin::openBin).also { screen = it }
        fill(shown)
        return shown.view
    }

    private fun fill(shown: CleanupScreen) =
        shown.show(CleanupStore.findings, CleanupStore.binBytes, CleanupStore.scanning,
            comparing())

    /** The changes to the similar photos that their list, if shown, was made after. */
    private var listed = 0

    private fun redraw() {
        screen?.takeIf { showing }?.let(::fill)
        if (browser.folder?.category != Category.SIMILAR_PHOTOS) return
        actions.topBar.update()
        // Not under a selection: what is ticked must stay where it is.
        if (listed != CleanupStore.similarChanges && !actions.selection.selecting) {
            listed = CleanupStore.similarChanges
            browser.reload()
        }
    }

    /** How far the comparing of photos has got, or null when it is done. */
    fun comparing(): String? = if (!CleanupStore.comparing) null else
        activity.getString(R.string.comparing_photos, CleanupStore.compared, CleanupStore.toCompare)

    /**
     * Asks first if deleting [chosen], from a list of sets, would take every file of one. [shown]
     * is the list they were picked in, or null to go by what the scan found. [delete] gets what
     * is to go; it may be called later, or never. False if this is none of this screen's business.
     */
    fun confirmDelete(
        chosen: List<ByteArray>, shown: Listing?, delete: (List<ByteArray>) -> Unit,
    ): Boolean {
        val category = browser.folder?.category ?: return false
        if (!CleanupStore.open || !category.cleanup) return false
        val section = CleanupStore.sectionOf(category)
        if (!section.inSets) return false
        val findings = CleanupStore.findings
        val keys = chosen.mapTo(HashSet(), ::keyOf)
        val all = shown?.let(::members) ?: findings.all(section)
        val touched = all.filter { keyOf(it.path) in keys }.mapTo(HashSet()) { it.set }
        val members = all.filter { it.set in touched }
        if (members.isEmpty()) return false
        val root = storageRootPath().toByteArray()
        Work.stat.execute {
            // Gone or written to since: no longer a copy that would be left.
            val values = LongArray(members.size * 2)
            val read = NativeCore.statEntries(
                root, packList(members.map { it.path }), 0, members.size, values)
            val there = members.indices.filter {
                it < read && values[it * 2] == members[it].size &&
                    values[it * 2 + 1] == members[it].time
            }.mapTo(HashSet()) { members[it] }
            Work.main.post {
                if (activity.isDestroyed || views.sheetShown) return@post
                val keep = Findings.wholeSets(members, keys) { it in there && findings.stays(it) }
                if (keep.isEmpty()) delete(chosen)
                else ask(section, chosen, keep, delete)
            }
        }
        return true
    }

    /** The list's entries with the sets they stand in. */
    private fun members(listing: Listing): List<Item>? {
        val sets = listing.sets ?: return null
        val sizes = listing.sizes ?: return null
        val times = listing.dates ?: return null
        return List(listing.list.count) { Item(listing.path(it), sizes[it], times[it], sets[it]) }
    }

    private fun ask(
        section: Section, chosen: List<ByteArray>, keep: List<Item>,
        delete: (List<ByteArray>) -> Unit,
    ) {
        val similar = section == Section.SIMILAR
        val kept = keep.mapTo(HashSet()) { keyOf(it.path) }
        val rest = chosen.filter { keyOf(it) !in kept }
        val choices = ArrayList<Choice>()
        // Nothing would be left to delete: then it is only yes or no.
        if (rest.isNotEmpty()) {
            choices.add(Choice(activity.getString(
                if (similar) R.string.keep_best else R.string.keep_newest), filled = true) {
                delete(rest)
            })
        }
        choices.add(Choice(activity.getString(
            if (rest.isEmpty()) R.string.delete else R.string.delete_all), danger = true) {
            delete(chosen)
        })
        views.sheets.ask(
            activity.getString(if (similar) R.string.every_photo_title else R.string.every_copy_title),
            null,
            activity.resources.getQuantityString(
                if (similar) R.plurals.every_photo else R.plurals.every_copy, keep.size, keep.size),
            *choices.toTypedArray())
    }

    /** An operation has finished: what it moved leaves the lists, what it put back returns. */
    fun finished(done: Finished, removed: Set<String>, written: Set<String>) {
        if (!CleanupStore.open) return
        CleanupStore.findings.drop(removed)
        val back = done.plan.kind == OpKind.RESTORE && CleanupStore.findings.restore(written)
        // A category's rows are only taken away, never added, without listing it again.
        if (back && inList) browser.reload()
        CleanupStore.countBin()
        redraw()
    }

    /** Cards or drives are out: their files leave the lists, and their bins the count. */
    fun volumesGone(roots: List<ByteArray>) {
        if (!CleanupStore.open) return
        CleanupStore.findings.drop(roots.map(::keyOf))
        if (inList) browser.reload()
        CleanupStore.countBin()
        redraw()
    }

    /** Notes what a move to the bin is about to take, if it starts from one of the lists. */
    fun starting(plan: Plan) {
        if (!CleanupStore.open || plan.kind != OpKind.TRASH) return
        if (browser.folder?.category?.cleanup != true) return
        plan.freeable = plan.sources.map(CleanupStore.findings::sizeOf)
    }

    /** "Free 1.2 GB now" for what [done] moved to the bin, or null. */
    fun offer(done: Finished): MessageAction? {
        val sizes = done.plan.freeable ?: return null
        val moved = done.outcomes.indices.filter { done.outcomes[it] is Outcome.Done }
        val bytes = moved.sumOf { sizes[it] }
        if (bytes <= 0) return null
        val size = Formatter.formatShortFileSize(activity, bytes)
        return MessageAction(activity.getString(R.string.free_now, size)) {
            // Exactly the files this moved there, by the ids the bin gave them.
            val ids = moved.map { nameIn((done.outcomes[it] as Outcome.Done).path) }
            val plan = Plan(OpKind.DELETE, ids, moved.map { done.plan.names[it] },
                moved.map { done.plan.folders[it] })
            views.sheets.ask(activity.getString(R.string.free_now_title, size), null,
                activity.resources.getQuantityString(
                    R.plurals.free_now_message, moved.size, moved.size),
                Choice(activity.getString(R.string.delete_forever), danger = true) {
                    actions.results.run(plan)
                })
        }
    }

    private lateinit var chipText: TextView

    private val chip by lazy {
        FrameLayout(activity).apply {
            setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), 0)
            addView(TextView(activity).apply {
                chipText = this
                textSize = Style.SECONDARY
                typeface = Style.BOLD
                gravity = Gravity.CENTER
                minHeight = activity.dp(Space.TOUCH)
                setTextColor(activity.getColor(R.color.ink))
                val cut = activity.dp(Style.CHIP_CUT).toFloat()
                background = Slant(activity.getColor(R.color.panel), cut, cut,
                    activity.dp(Style.CHIP_INSET))
                foreground = activity.pressSlant(cut, cut, activity.dp(Style.CHIP_INSET))
                setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener { actions.selection.selectAll(::notFirst) }
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    /** Each set starts with the one to keep: the newest copy, or the best photo. */
    private fun notFirst(listing: Listing, i: Int): Boolean {
        val sets = listing.sets ?: return false
        return i > 0 && sets[i - 1] == sets[i]
    }

    /** What stands above the dock over a list of sets. */
    fun chips(category: Category): View = chip.also {
        chipText.setText(if (category == Category.SIMILAR_PHOTOS) R.string.select_but_best
            else R.string.select_but_newest)
    }

    fun destroy() {
        // A newer activity's may already be there.
        if (CleanupStore.onChange === listener) CleanupStore.onChange = null
        if (activity.isFinishing) CleanupStore.close()
    }
}
