package app.blitzfiles.external

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Parcelable
import android.text.TextUtils
import android.text.format.Formatter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.blitzfiles.MainActivity
import app.blitzfiles.R
import app.blitzfiles.archive.isArchiveName
import app.blitzfiles.core.DOT
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.childPath
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.ops.Look
import app.blitzfiles.ops.OpKind
import app.blitzfiles.ops.Operations
import app.blitzfiles.ops.Pick
import app.blitzfiles.ops.SaveTarget
import app.blitzfiles.ops.Session
import app.blitzfiles.ops.textButton
import app.blitzfiles.view.viewKind
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.UUID

/** How long opening may take before it says so, ms. */
private const val SLOW_MS = 300L
private const val TICK_MS = 100L
/** The room inside a sheet at each side, dp. */
private const val SHEET_SIDE = 20

/** A file another app asked to have shown: itself, or a copy in the cache. */
private class Shown(val path: ByteArray, val copy: Boolean)

/** What has been done of one request. It outlives a theme or font size change. */
private class Visit {
    var items: List<SaveItem>? = null
    var shown: Shown? = null
    /** Saving what is on show, to go back to it if that is cancelled. */
    var keeping = false
    var job: SaveJob? = null
    val folder = UUID.randomUUID().toString()
}

/**
 * The app's screen when another app asks for it: to keep files, to choose one, or to show one.
 * It runs in a process of its own, so that nothing it does touches Blitz as the user left it.
 */
class ExternalActivity : MainActivity() {
    private lateinit var request: Request
    private lateinit var visit: Visit
    private var opening: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        request = parse(intent)
        val old = current?.get()
        if (savedInstanceState == null) {
            // One request at a time.
            if (old != null && old !== this && !old.isDestroyed) {
                old.superseded = true
                old.finish()
            }
            Session.clear()
            last = null
        }
        current = WeakReference(this)
        visit = last ?: Visit().also { last = it }
        Modes.active = true
        val choose = request as? Request.Choose
        Modes.choose = choose?.let { ChooseMode(it.types, it.multiple) }?.also {
            it.activity = this
            it.say = { text -> parts.views.say(text) }
            it.tick = { path ->
                val parent = app.blitzfiles.core.parentPath(path)
                parts.browser.navigate(parent, tapped = null, restore = false, select = path)
            }
        }
        Modes.viewerClosed = ::leaveIfDone
        Modes.saveCopy = ::keep
        super.onCreate(savedInstanceState)
        val refused = request as? Request.Refused ?: return
        Toast.makeText(this, if (refused.tooMany) getString(R.string.too_many, MOST_ITEMS)
            else getString(R.string.cannot_open_file), Toast.LENGTH_LONG).show()
        finish()
    }

    /** Reads the intent. Whatever it holds that isn't what it should be is left out. */
    private fun parse(intent: Intent): Request = try {
        val streams = ArrayList<String>()
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            val extra = intent.extras?.get(Intent.EXTRA_STREAM)
            when (extra) {
                is Uri -> streams.add(extra.toString())
                is ArrayList<*> -> extra.forEach { if (it is Uri) streams.add(it.toString()) }
                else -> intent.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let {
                        streams.add(it.toString())
                    }
                }
            }
        }
        classify(intent.action, intent.type, intent.dataString, streams,
            intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList(),
            intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    } catch (e: RuntimeException) {
        Request.Refused()
    }

    override fun ready() {
        // After the first screen is put together.
        parts.views.root.post {
            if (isDestroyed || isFinishing) return@post
            val job = visit.job
            when {
                job != null -> watch(job)
                visit.keeping -> askFolder()
                else -> when (val asked = request) {
                    is Request.Save -> describe(asked)
                    is Request.Choose -> parts.views.say(Modes.choose!!.title)
                    is Request.Show -> show(asked)
                    is Request.Refused -> {}
                }
            }
        }
    }

    // Keeping files

    private fun describe(asked: Request.Save) {
        if (visit.items != null) return askFolder()
        val app = applicationContext
        val type = intent.type
        val fallback = getString(R.string.unnamed_file)
        Thread({
            val items = asked.uris.map {
                val uri = Uri.parse(it)
                val named = Incoming.describe(app, uri, type.takeIf { asked.uris.size == 1 }, fallback)
                SaveItem(uri, named.name, named.size)
            }
            Work.main.post {
                if (isDestroyed) return@post
                visit.items = items
                askFolder()
            }
        }, "blitz-names").start()
    }

    /** Puts up the folder picker for [Visit.items]. */
    private fun askFolder() {
        val items = visit.items ?: return
        val there = Session.pick != null
        val line = if (items.size == 1) getString(R.string.saving_item, items[0].name)
            else resources.getQuantityString(R.plurals.saving_items, items.size, items.size)
        Session.pick = Pick(OpKind.COPY, items.map { ByteArray(0) },
            items.map { it.name.toByteArray() }, items.map { false },
            saving = SaveTarget(line, ::save, ::cancelled))
        if (!there) {
            val root = storageRootPath().toByteArray()
            val downloads = childPath(root, StorageFolders.DOWNLOAD.toByteArray())
            parts.browser.openFolder(
                if (File(String(downloads)).isDirectory) downloads else root)
            parts.browser.beginPick()
        }
        parts.actions.render()
    }

    private fun cancelled() {
        if (!visit.keeping) return finish()
        visit.keeping = false
        visit.items = null
        parts.browser.goHome()
        display()
    }

    private fun save(dest: ByteArray) {
        val items = visit.items ?: return
        val job = SaveJob.start(this, items, File(String(dest, Charsets.UTF_8)))
            ?: return parts.views.say(R.string.busy)
        Session.pick = null
        parts.browser.pickEnded()
        parts.actions.render()
        visit.job = job
        watch(job)
    }

    private fun watch(job: SaveJob) {
        val line = detail()
        var sheet = false
        fun update() {
            if (isDestroyed) return
            if (job.ended) {
                if (sheet) {
                    sheet = false
                    parts.views.hideSheet()
                }
                ended(job)
                return
            }
            val of = getString(R.string.view_position, job.index + 1, job.items.size)
            val bytes = if (job.total > 0) "${(job.done * 100 / job.total).coerceAtMost(100)}%"
                else Formatter.formatShortFileSize(this, job.done)
            line.text = if (job.items.size == 1) bytes else "$of$DOT$bytes"
        }
        job.onChange = ::update
        if (!job.ended) {
            sheet = true
            panel(getString(R.string.saving), line, R.string.cancel, job::cancel) {
                // Dragged away or Back: cancelled. A new theme only makes the screen again.
                if (sheet && !isChangingConfigurations && !isDestroyed) job.cancel()
            }
        }
        update()
    }

    /** Says what was saved and where, or what went wrong. */
    private fun ended(job: SaveJob) {
        visit.job = null
        job.onChange = null
        val failure = job.failure
        val saved = job.saved
        if (failure == Failure.CANCELLED && saved.isEmpty()) return finish()
        parts.browser.refreshAfter(emptySet(), saved.mapTo(HashSet()) { keyOf(it.path.toByteArray()) })
        val where = folderName(job.dest)
        val done = when {
            saved.isEmpty() -> ""
            saved.size == 1 -> getString(R.string.saved_one, saved[0].name, where)
            else -> resources.getQuantityString(R.plurals.saved_many, saved.size, saved.size, where)
        }
        val zip = saved.singleOrNull()?.path?.toByteArray()?.takeIf {
            visit.keeping && failure == null && isArchiveName(it)
        }
        visit.keeping = false
        // A ZIP was saved to be looked into.
        if (zip != null) {
            parts.views.say(done)
            parts.browser.openFolder(zip)
            return
        }
        val words = detail().apply {
            text = if (failure == null) done else listOf(getString(reason(failure)), done,
                getString(R.string.saved_part, saved.size, job.items.size))
                .filter { it.isNotEmpty() }.joinToString("\n")
        }
        panel(getString(if (failure == null) R.string.saved else R.string.not_saved), words,
            R.string.done, { parts.views.hideSheet() }) {
            if (!isChangingConfigurations && !isDestroyed) finish()
        }
    }

    private fun folderName(folder: File): String {
        val path = folder.path
        val root = storageRootPath()
        return when {
            path == root -> getString(R.string.internal_storage)
            path.startsWith("$root/") -> path.substring(root.length + 1)
            else -> Volumes.shortFolder(path) ?: path
        }
    }

    private fun reason(failure: Failure) = when (failure) {
        Failure.CANCELLED -> R.string.save_cancelled
        Failure.TOO_BIG -> R.string.error_too_big
        Failure.NO_SPACE -> R.string.error_space
        Failure.CANNOT_READ -> R.string.cannot_read_shared
        Failure.CANNOT_WRITE -> R.string.cannot_write_here
        Failure.NOT_ALLOWED -> R.string.error_not_allowed
    }

    // Showing a file

    private fun show(asked: Request.Show) {
        if (visit.shown != null) return display()
        val app = applicationContext
        val uri = Uri.parse(asked.uri)
        val folder = File(incomingDir(this), visit.folder)
        val fallback = getString(R.string.unnamed_file)
        val signal = CancellationSignal()
        opening = signal
        val line = detail().apply { setText(R.string.opening) }
        var sheet = false
        var copied = 0L
        var length = -1L
        var done = false
        val slow = object : Runnable {
            override fun run() {
                if (done || isDestroyed) return
                if (copied > 0) line.text = if (length > 0) {
                    getString(R.string.zip_opening, (copied * 100 / length).toInt())
                } else Formatter.formatShortFileSize(app, copied)
                if (!sheet) {
                    sheet = true
                    panel(getString(R.string.opening), line, R.string.cancel,
                        { parts.views.hideSheet() }) {
                        if (!done && !isChangingConfigurations && !isDestroyed) {
                            signal.cancel()
                            finish()
                        }
                    }
                }
                Work.main.postDelayed(this, TICK_MS)
            }
        }
        Work.main.postDelayed(slow, SLOW_MS)
        Thread({
            var shown: Shown? = null
            var failure = 0
            try {
                // What was left behind when an earlier request was cut short.
                incomingDir(app).listFiles()?.forEach {
                    if (it.name != folder.name) it.deleteRecursively()
                }
                var name = Incoming.describe(app, uri, asked.type, fallback).name
                if (!canShow(name)) {
                    val type = asked.type?.takeIf { '*' !in it }
                    val extension = type?.let(
                        android.webkit.MimeTypeMap.getSingleton()::getExtensionFromMimeType)
                    if (extension != null) name = "$name.$extension"
                }
                val opened = Incoming.open(app, uri, signal)
                opened.stream.use { input ->
                    val path = opened.path?.takeIf { canShow(it.substringAfterLast('/')) }
                    if (path != null) {
                        shown = Shown(path.toByteArray(), copy = false)
                    } else if (!canShow(name)) {
                        failure = R.string.cannot_show_kind
                    } else {
                        folder.mkdirs()
                        val limit = limitFor(folder.usableSpace, LOOK_MOST)
                        val over = if (limit == LOOK_MOST) Failure.TOO_BIG else Failure.NO_SPACE
                        if (opened.length > limit) throw CopyFailed(over)
                        length = opened.length
                        val copy = File(folder, name)
                        FileOutputStream(copy).use { out ->
                            copyLimited(input, out, limit, over, signal::isCanceled) { copied = it }
                        }
                        shown = Shown(copy.path.toByteArray(), copy = true)
                    }
                }
            } catch (e: CopyFailed) {
                failure = if (e.failure == Failure.TOO_BIG) R.string.too_big_to_show
                    else reason(e.failure)
            } catch (e: Exception) {
                failure = R.string.cannot_read_shared
            }
            if (shown == null) folder.deleteRecursively()
            Work.main.post {
                done = true
                Work.main.removeCallbacks(slow)
                if (isDestroyed || signal.isCanceled) return@post
                if (sheet) parts.views.hideSheet()
                visit.shown = shown
                if (shown != null) display()
                else {
                    Toast.makeText(app, failure, Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }, "blitz-open").start()
    }

    private fun canShow(name: String) = viewKind(name) != null || isArchiveName(name.toByteArray())

    private fun display() {
        val shown = visit.shown ?: return
        if (!isArchiveName(shown.path)) {
            if (!parts.opener.show(shown.path)) {
                Toast.makeText(this, R.string.cannot_show_kind, Toast.LENGTH_LONG).show()
                finish()
            }
            return
        }
        // Looking inside, and extracting, need the file to be somewhere.
        if (!shown.copy) return parts.browser.openFolder(shown.path)
        val words = detail().apply { setText(R.string.zip_save_first) }
        var saving = false
        val name = String(shown.path, Charsets.UTF_8).substringAfterLast('/')
        panel(name, words, R.string.save_to_folder, {
            saving = true
            parts.views.hideSheet()
            keep(shown.path)
        }) {
            if (!saving && !isChangingConfigurations && !isDestroyed) finish()
        }
    }

    /** Saves the copy on show into a folder the user chooses. */
    private fun keep(path: ByteArray) {
        val file = File(String(path, Charsets.UTF_8))
        visit.items = listOf(SaveItem(null, file.name, file.length(), file))
        visit.keeping = true
        parts.opener.close()
        askFolder()
    }

    /** The viewer was what was asked for: closing it goes back to the app that asked. */
    private fun leaveIfDone() {
        Work.main.post {
            val done = request is Request.Show && !isDestroyed && !visit.keeping &&
                !parts.opener.showing && Session.pick == null && parts.views.homeShown &&
                parts.browser.target.isEmpty() && Operations.running == null &&
                Operations.finished == null
            if (done) finish()
        }
    }

    override fun onDestroy() {
        val gone = isFinishing
        super.onDestroy()
        if (!gone) return
        opening?.cancel()
        // Also the copy of what was shown, unless it is still being saved.
        if (visit.job == null) {
            val folder = File(incomingDir(this), visit.folder)
            Thread({ folder.deleteRecursively() }, "blitz-tidy").start()
        }
        if (last === visit) last = null
    }

    // Sheets

    private fun detail() = TextView(this).apply {
        textSize = Style.DETAIL
        setTextColor(getColor(R.color.ink_soft))
    }

    private fun panel(
        title: String, words: TextView, button: Int, pressed: () -> Unit, closed: () -> Unit,
    ) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val side = dp(SHEET_SIDE)
            setPadding(side, side, side, side)
            addView(TextView(context).apply {
                text = title
                textSize = Style.BODY
                typeface = Style.BOLD
                setTextColor(getColor(R.color.ink))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(0, 0, 0, dp(Space.TITLE_LINE))
            })
            addView(words)
            addView(textButton(getString(button), Look.TONAL, pressed),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Space.MID) })
        }
        parts.views.sheets.custom(title, column, closed)
    }

    private companion object {
        var current: WeakReference<ExternalActivity>? = null
        var last: Visit? = null
    }
}
