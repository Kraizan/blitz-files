package app.blitzfiles.view

import android.app.Activity
import app.blitzfiles.BuildConfig
import app.blitzfiles.R
import app.blitzfiles.archive.isArchiveCopy
import app.blitzfiles.archive.isArchiveName
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.FileRow
import app.blitzfiles.cleanup.Opened
import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.isWithin
import app.blitzfiles.core.textOf
import app.blitzfiles.external.Modes
import app.blitzfiles.external.isIncomingCopy
import app.blitzfiles.home.Category
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.ops.Session
import app.blitzfiles.view.audio.Audio

/**
 * Decides whether Blitz shows a file itself, and opens the viewer for it. The viewer is made at
 * the first opening, so that starting and browsing make nothing of it.
 */
class Opener(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val files: FileActions,
    private val actions: Actions,
    private val browser: Browser,
) {
    var viewer: Viewer? = null
        private set

    val showing get() = viewer?.showing == true

    private var audio: Audio? = null

    private fun made() = viewer ?: Viewer(activity, views, root, files, actions, browser).also {
        viewer = it
        actions.results.onFiles = it::filesChanged
    }

    private fun player() = audio ?: Audio(activity, views).also { audio = it }

    /** A new activity, and audio was playing in the old one. */
    fun resumeAudio() {
        if (Audio.waiting) player()
    }

    /** Blitz is left: the sound stops, unless the activity is only being made again. */
    fun stopped() {
        if (!activity.isChangingConfigurations) audio?.pause()
    }

    fun destroy() {
        audio?.destroy()
        viewer?.destroy()
    }

    /** A build held to a test folder shows only what is in it. */
    private fun mayOpen(path: ByteArray): Boolean {
        if (BuildConfig.TEST_ROOT.isEmpty()) return true
        val text = String(path, Charsets.ISO_8859_1)
        return (text.startsWith(BuildConfig.TEST_ROOT + "/") || isArchiveCopy(activity, path) ||
            isIncomingCopy(activity, path)) &&
            "/../" !in "$text/"
    }

    /** A name that isn't valid UTF-8 can't be a page among others. */
    private fun text(path: ByteArray) = textOf(path)

    private fun kindOf(path: String) = viewKind(path.substringAfterLast('/'))

    private fun kindOfName(path: ByteArray) = kindOf(String(path, Charsets.UTF_8))

    private fun open(
        path: ByteArray, others: () -> List<String>, source: Source?,
        queue: () -> List<ByteArray> = { others().map { it.toByteArray() } },
        /** Another app asked for Blitz, whatever the setting says. */
        asked: Boolean = false,
        /** Where a PDF begins, from 0. */
        page: Int = 0,
    ): Boolean {
        if (!asked && !Prefs.openInBlitz(activity)) return false
        // An archive opens as a folder. One that is itself inside an archive goes to another app.
        if (isArchiveName(path) && isWithin(path, Volumes.of(path)?.root ?: root) && mayOpen(path)) {
            if (views.sheetShown) views.hideSheet()
            browser.openFolder(path)
            Opened.note(activity, path)
            return true
        }
        val name = String(path, Charsets.UTF_8).substringAfterLast('/')
        val kind = viewKind(name) ?: return false
        val file = text(path)
        if (kind == ViewKind.PHOTO && file == null || !mayOpen(path)) return false
        // Opened from a sheet, as from Details: the sheet would lie over what opens.
        if (views.sheetShown) views.hideSheet()
        when {
            kind == ViewKind.AUDIO -> player().play(path) {
                queue().filter { kindOfName(it) == ViewKind.AUDIO && mayOpen(it) }
                    .ifEmpty { listOf(path) }
            }
            kind == ViewKind.PDF -> made().openAlone(path, PdfContent(activity, page), source)
            kind == ViewKind.TEXT -> made().openAlone(path, TextContent(activity), source)
            file == null -> made().openVideo(path)
            else -> made().open(file, {
                others().filter { kindOf(it)?.pages == true && mayOpen(it.toByteArray()) }
            }, source)
        }
        Opened.note(activity, path)
        return true
    }

    /** A file by itself, as from Details. */
    fun openFile(path: ByteArray) =
        taken(path) || open(path, { listOfNotNull(text(path)) }, null)

    /** A file another app asked Blitz to show. */
    fun show(path: ByteArray) = open(path, { listOfNotNull(text(path)) }, null, asked = true)

    /** True if a request from another app takes a tap on a file for itself. */
    private fun taken(path: ByteArray): Boolean {
        if (!Modes.active) return false
        val choose = Modes.choose
        if (choose != null) {
            // A ZIP that wasn't asked for is still a folder to look in.
            if (isArchiveName(path) && !choose.fits(path)) return false
            choose.offered(path)
            return true
        }
        if (Session.pick == null) return false
        views.say(R.string.choose_folder)
        return true
    }

    /** Entry [i] of the list on screen: its list is what is swiped through. */
    fun openEntry(listing: Listing, i: Int): Boolean {
        // Read only when asked, off the main thread: a list can hold tens of thousands.
        // Similar photos are swiped through a set at a time.
        val set = listing.sets.takeIf { listing.category == Category.SIMILAR_PHOTOS }
        fun entries() = (0 until listing.list.count)
            .filter { listing.list.type(it) != PackedList.DIRECTORY }
            .filter { set == null || set[it] == set[i] }.map { listing.path(it) }
        val page = listing.inside?.takeIf { i >= it.from }?.let { it.pages[i - it.from] } ?: 0
        return open(listing.path(i), { entries().mapNotNull(::text) },
            Source(::rowPicture, ::revealRow), ::entries, page = page)
    }

    /** One of home's recent cards, among [recent]. */
    fun openRecent(path: ByteArray, recent: List<String>, source: Source) =
        taken(path) || open(path, { recent }, source)

    private fun row(path: String): FileRow? {
        val list = views.list
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as FileRow
            val listing = row.listing ?: continue
            if (String(listing.path(row.position), Charsets.UTF_8) == path) return row
        }
        return null
    }

    private fun rowPicture(path: String): Box? {
        if (views.homeShown) return null
        val row = row(path) ?: return null
        return row.pictureBox()
    }

    /** Scrolls the list, if it has to, so that [path]'s row is in sight. */
    private fun revealRow(path: String) {
        if (views.homeShown || row(path) != null) return
        val listing = (views.list.adapter as? app.blitzfiles.browse.FileListAdapter)?.listing
            ?: return
        val bytes = path.toByteArray()
        val at = (0 until listing.list.count).firstOrNull { listing.path(it).contentEquals(bytes) }
            ?: return
        views.layout.scrollToPositionWithOffset(at, views.list.height / 3)
    }

    fun close() {
        viewer?.close()
    }
}
