package app.blitzfiles.browse

import app.blitzfiles.NativeCore
import app.blitzfiles.core.Listing
import app.blitzfiles.core.Priority
import app.blitzfiles.core.Turns
import app.blitzfiles.core.Work
import app.blitzfiles.design.onNextFrameCommitted

/**
 * A folder sorted by size that lacks totals is added up, and then put in order, once. Until then
 * it is as it is. Main thread only.
 */
internal class SizeTotals(
    private val views: BrowserViews,
    private val pane: ListPane,
    private val folder: () -> Listing?,
    private val replace: (Listing) -> Unit,
    /** Search results lie over the folder. */
    private val covered: () -> Boolean,
    /** Runs the change once nothing is touching the list, if it is still wanted. */
    private val whenStill: (() -> Boolean, () -> Unit) -> Unit,
) {
    /** The number of the latest adding up of folders. */
    @Volatile
    private var job = 0
    private var adding = false

    fun stop() {
        if (!adding) return
        adding = false
        NativeCore.folderSizesCancel(job++)
    }

    /** Adds up what is on screen, if it waits for that. */
    fun start() {
        val shown = folder() ?: return
        val dir = shown.dir ?: return
        if (!shown.sizesPending) return
        stop()
        adding = true
        val mine = ++job
        val width = pane.width()
        val hidden = shown.flags and NativeCore.FLAG_SHOW_HIDDEN != 0
        Work.sizes.execute {
            val added = mine == job && Turns.take(Priority.FOLDER_SIZES) {
                FolderSizes.addUp(dir, shown.raw, hidden, mine)
            } == true
            if (!added) return@execute
            Work.sort.execute sort@{
                val next = Sorting.arrange(dir, shown.raw, shown.order, shown.flags, useKept = false) {
                    mine != job
                } ?: return@sort
                // Changed while it was added up: the next listing sees to it.
                next.sizesPending = false
                next.grid = shown.grid
                pane.sortRows.prepare(next, 0, if (next.grid) FIRST_CELLS else FIRST_ROWS, width)
                Work.main.post { settle(mine, shown, next) }
            }
        }
    }

    /** Puts [next], with its totals, in place of [shown], once nothing is touching the list. */
    private fun settle(mine: Int, shown: Listing, next: Listing) =
        whenStill({ mine == job && folder() === shown }) { apply(shown, next) }

    private fun apply(shown: Listing, next: Listing) {
        adding = false
        if (next.folderTotals == shown.folderTotals && next.sameAs(shown)) {
            shown.sizesPending = false
            return
        }
        next.grid = shown.grid
        next.openMs = shown.openMs
        next.parts = shown.parts
        replace(next)
        if (covered()) return
        // The place in the list stays; the entries move under it.
        val layout = views.layout
        val first = layout.findFirstVisibleItemPosition()
        val offset = layout.findViewByPosition(first)
            ?.let { layout.getDecoratedTop(it) - views.list.paddingTop } ?: 0
        pane.display(next)
        if (first >= 0) layout.scrollToPositionWithOffset(first, offset)
        views.list.onNextFrameCommitted {
            pane.loading.loadDetails()
            pane.adapter.loadThumbnails()
        }
    }
}
