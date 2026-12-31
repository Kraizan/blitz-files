package app.blitzfiles.view

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Insets
import android.os.Debug
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.archive.copyOrigin
import app.blitzfiles.archive.isArchiveCopy
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.DOT
import app.blitzfiles.core.Dates
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Work
import app.blitzfiles.core.extensionOf
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.nameIn
import app.blitzfiles.core.parentPath
import app.blitzfiles.design.About
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.dp
import app.blitzfiles.design.slantFill
import app.blitzfiles.external.Modes
import app.blitzfiles.external.isIncomingCopy
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.ops.OpKind
import app.blitzfiles.ops.Plan
import app.blitzfiles.preview.Detailed
import app.blitzfiles.preview.Details
import app.blitzfiles.similar.AlikeList
import app.blitzfiles.similar.Titles
import app.blitzfiles.view.media.VideoControls
import app.blitzfiles.view.media.VideoPane

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
/** The button under "can't be shown", dp. */
private const val OPEN_WITH_WIDE = 200
private const val STREAM_OR_SOURCE = "ts"

/** Where a file was opened from: its picture there, and how to bring it into sight. */
class Source(
    /** In window pixels, or null if it isn't on screen. */
    val cell: (path: String) -> Box?,
    val reveal: (path: String) -> Unit = {},
)

/**
 * The frame every viewer sits in: a layer over the app, with its bars, its way back and the
 * four actions on the file on show. Photos and videos are paged by [PhotoStage]; a PDF or a
 * text is a [Content] alone. Made at the first opening.
 */
class Viewer(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private val files: FileActions,
    private val actions: Actions,
    private val browser: Browser,
) : StageHost {
    private val pages = PhotoPages(root, ::pageChanged)
    private val stage = PhotoStage(activity, pages, this)
    private val plain = bars(themed = false)
    private val themed by lazy { bars(themed = true) }
    private var bars = plain
    private var edges = Insets.NONE
    private var keyboard = 0
    private val dates = Dates()
    private var source: Source? = null
    private var album: Album? = null
    private var forwards = true
    /** The file on show alone, and what shows it. */
    private var alone: ByteArray? = null
    private var content: Content? = null
    private var slot: VideoSlot? = null
    private var controls: VideoControls? = null
    /** The page the video's view holds, where it goes, and whether a tap opened it. */
    private var videoPath: String? = null
    private var videoBox: Box? = null
    private var byTap = false
    private var unplayable: String? = null
    /** Counts openings, so that a list worked out for an earlier one is dropped. */
    private var opening = 0
    private var openedAt = 0L
    private var swipedAt = 0L
    private var firstDrawn = ""

    private val holder = FrameLayout(activity)

    private val cantShow = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        val side = activity.dp(Space.EDGE)
        setPadding(side, side, side, side)
    }
    private val cantText = TextView(activity).apply {
        textSize = Style.BODY
        gravity = Gravity.CENTER
        setPadding(0, activity.dp(Space.MID), 0, activity.dp(Space.MID))
    }
    private val cantMark = ImageView(activity).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val layer = FrameLayout(activity).apply {
        addView(stage, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(holder, FrameLayout.LayoutParams(MATCH, MATCH))
        cantShow.addView(cantMark, LinearLayout.LayoutParams(WRAP, WRAP))
        // Its own width: a column would give it the button's, and cut the words.
        cantShow.addView(cantText, LinearLayout.LayoutParams(WRAP, WRAP))
        cantShow.addView(TextView(activity).apply {
            setText(R.string.open_with)
            textSize = Style.SECONDARY
            typeface = Style.BOLD
            gravity = Gravity.CENTER
            minHeight = activity.dp(Space.TOUCH)
            setTextColor(activity.getColor(R.color.on_spark))
            // The slant of the player's play button.
            slantFill(R.color.spark, Style.CORNER)
            isFocusable = true
            setOnClickListener { openWith() }
        }, LinearLayout.LayoutParams(activity.dp(OPEN_WITH_WIDE), WRAP))
        addView(cantShow, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        addView(bars.top, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))
        addView(bars.bottom, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        setOnApplyWindowInsetsListener { _, insets ->
            // The same with the phone's bars hidden, so that nothing moves.
            val at = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            edges = at
            // A password field must stay above the keyboard.
            keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
            post(::placeMessages)
            bars.insets(at.left, at.top, at.right, at.bottom)
            WindowInsets.CONSUMED
        }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> post(::placeMessages) }
    }

    var showing = false
        private set
    private var lightBars = 0

    private fun bars(themed: Boolean) = ViewerBars(activity, themed,
        { content?.wrap = it }, { close() }, ::share, ::delete, ::details, ::more, ::extract,
        ::keep)

    /** The dark bars, or those in the app's colours, with the phone's bar icons to match. */
    private fun use(next: ViewerBars) {
        activity.window.insetsController?.setSystemBarsAppearance(
            if (next.themed) lightBars else 0, LIGHT)
        if (next === bars) return
        for ((old, new) in listOf(bars.top to next.top, bars.bottom to next.bottom)) {
            val params = old.layoutParams
            val at = layer.indexOfChild(old)
            layer.removeViewAt(at)
            layer.addView(new, at, params)
        }
        bars = next
        next.insets(edges.left, edges.top, edges.right, edges.bottom)
    }

    /** The file on show. */
    private val file get() = alone ?: album?.current?.toByteArray()

    /**
     * Opens a photo or video at [first]. [all] works out the others of its list, in order; it
     * runs off the main thread.
     */
    fun open(first: String, all: () -> List<String>, from: Source?) {
        begin(from)
        val made = Album(listOf(first), 0)
        album = made
        alone = null
        byTap = true
        forwards = true
        stage.album = made
        stage.visibility = View.VISIBLE
        markCopy(first.toByteArray())
        want()
        stage.open(cellOf(first))
        describe()
        val asked = opening
        Thread({
            val list = all()
            Work.main.post {
                if (asked != opening || !showing) return@post
                made.fill(list)
                want()
                stage.current()
                describe()
            }
        }, "blitz-album").start()
    }

    /** A PDF or a text, by itself. */
    fun openAlone(path: ByteArray, shown: Content, from: Source?) {
        begin(from)
        album = null
        alone = path
        content = shown
        alone(path)
        if (shown.themed) {
            use(themed)
            bars.title(String(path, Charsets.UTF_8).substringAfterLast('/'))
            bars.line("")
            bars.show(true, animate = false)
            layer.setBackgroundColor(activity.getColor(R.color.background))
        }
        // After the bars are the ones it will use.
        markCopy(path)
        holder.addView(shown.view, FrameLayout.LayoutParams(MATCH, MATCH))
        shown.show(path, events(path))
        layer.requestApplyInsets()
        layer.post(::placeMessages)
    }

    /** A video by itself: one whose name isn't text, which no list of pages can hold. */
    fun openVideo(path: ByteArray, from: Source? = null) {
        begin(from)
        album = null
        alone = path
        alone(path)
        markCopy(path)
        val made = video()
        made.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        made.pane.visibility = View.VISIBLE
        made.pane.play(path)
        bars.extra(controls)
    }

    private fun alone(path: ByteArray) {
        stage.visibility = View.GONE
        layer.setBackgroundColor(activity.getColor(R.color.viewer_ground))
        bars.title(String(path, Charsets.UTF_8).substringAfterLast('/'))
        bars.line("")
    }

    private fun events(path: ByteArray) = object : ContentEvents {
        override fun tapped() = this@Viewer.tapped()
        override fun info(line: CharSequence) {
            if (alone !== path) return
            bars.line(line)
            bars.wrap(content?.wrap)
        }
        override fun failed(reason: CharSequence?) {
            if (alone !== path) return
            // .ts is TypeScript or a video stream, and only reading it tells which. Not from
            // inside the content's own call, which this would tear down.
            val stream = content is TextContent &&
                extensionOf(String(path, Charsets.UTF_8)) == STREAM_OR_SOURCE
            if (stream) layer.post { if (alone === path) openVideo(path, source) }
            else cannot(true, reason)
        }
    }

    private fun begin(from: Source?) {
        opening++
        openedAt = Perf.now()
        firstDrawn = ""
        swipedAt = 0
        source = from
        unplayable = null
        cannot(false)
        releaseContent()
        layer.setBackgroundColor(0)
        if (showing) {
            use(plain)
            bars.show(true, animate = false)
            return
        }
        showing = true
        views.hideKeyboard()
        views.cover(layer)
        val window = activity.window.insetsController
        lightBars = window?.systemBarsAppearance ?: 0
        use(plain)
        bars.show(true, animate = false)
    }

    /** Back, x, or a drag down. */
    fun close() {
        if (!showing) return
        val shown = album?.current
        releaseContent()
        VideoPane.closeViewer()
        phoneBars(true)
        activity.window.insetsController?.setSystemBarsAppearance(lightBars, LIGHT)
        views.uncover()
        bars.show(false, animate = true)
        cannot(false)
        showing = false
        opening++
        Modes.viewerClosed?.invoke()
        if (alone != null || shown == null) return gone()
        source?.reveal?.invoke(shown)
        // After the list has been laid out where it now is.
        val closed = opening
        stage.post { if (closed == opening) stage.close(cellOf(shown), ::gone) }
    }

    private fun gone() {
        if (showing) return
        stage.release()
        pages.clear()
        album = null
        alone = null
        source = null
        views.remove(layer)
    }

    private fun releaseContent() {
        content?.let {
            holder.removeView(it.view)
            it.release()
        }
        content = null
        stopVideo()
        bars.extra(null)
        bars.wrap(null)
    }

    private fun cellOf(file: String): Box? {
        val box = source?.cell?.invoke(file) ?: return null
        val at = IntArray(2)
        views.root.getLocationInWindow(at)
        return Box(box.left - at[0], box.top - at[1], box.width, box.height)
    }

    private fun want() {
        val shown = album ?: return
        pages.want(wantedOffsets(shown.index, shown.count, forwards).map { shown.at(it)!! })
    }

    private fun pageChanged(page: Page) {
        if (!showing || page.path != album?.current) return
        val source = if (page.sharp != null) "sharp" else if (page.soft != null) "ready" else "cache"
        if (firstDrawn.isEmpty() && page.picture != null) {
            firstDrawn = source
            Perf.log("viewer first=${Perf.ms(openedAt)} source=$source")
        }
        if (page.sharp != null) {
            if (swipedAt != 0L) Perf.log("swipe ready=no sharp=${Perf.ms(swipedAt)}")
            else if (openedAt != 0L) {
                Perf.log("viewer sharp=${Perf.ms(openedAt)} px=${page.width}x${page.height}" +
                    memory())
            }
            swipedAt = 0
            openedAt = 0
        }
        stage.current()
        describe()
    }

    private fun memory(): String {
        val heap = Runtime.getRuntime()
        return " java=${(heap.totalMemory() - heap.freeMemory()) shr 20}MB" +
            " native=${Debug.getNativeHeapAllocatedSize() shr 20}MB" +
            " pictures=${(pages.bytes + stage.tileBytes) shr 20}MB"
    }

    /** The name, place, size and date of the photo on show. */
    private fun describe() {
        val shown = album ?: return
        val page = pages.page(shown.current)
        val name = shown.current.substringAfterLast('/')
        bars.title(name)
        val parts = ArrayList<String>(3)
        if (shown.count > 1) {
            parts.add(activity.getString(R.string.view_position, shown.index + 1, shown.count))
        }
        if (page != null && page.size >= 0) {
            parts.add(Formatter.formatShortFileSize(activity, page.size))
        }
        if (page != null && page.modified >= 0) parts.add(dates.day(page.modified))
        bars.line(parts.joinToString(DOT))
        stage.contentDescription = "$name, ${parts.joinToString(", ")}"
        val failed = unplayable == shown.current || page?.failed == true && page.picture == null
        cannot(failed)
        bars.extra(if (page?.video == true && !failed) video().let { controls } else null)
    }

    /** The app as its dark theme has it. */
    private fun dark() = activity.createConfigurationContext(
        Configuration(activity.resources.configuration).apply {
            uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or
                Configuration.UI_MODE_NIGHT_YES
        })

    private fun cannot(on: Boolean, reason: CharSequence? = null) {
        if (on) file?.let {
            val name = String(it, Charsets.UTF_8).substringAfterLast('/')
            val kind = iconFor(name).takeIf { found -> found != 0 } ?: ICON_FILE
            // The mark's colours go with the ground it stands on.
            val ground = if (bars.themed) activity else dark()
            cantMark.setImageBitmap(TypeArt(ground).of(kind, name, false))
            cantShow.setBackgroundColor(activity.getColor(
                if (bars.themed) R.color.background else R.color.viewer_bar))
            cantText.setTextColor(activity.getColor(
                if (bars.themed) R.color.ink else R.color.viewer_ink))
            cantText.text = reason ?: activity.getString(when {
                viewKind(name) == ViewKind.PHOTO -> R.string.cant_show_photo
                kind == ICON_VIDEO || extensionOf(name) == STREAM_OR_SOURCE ->
                    R.string.cant_play_video
                else -> R.string.cant_show_file
            })
        }
        cantShow.visibility = if (on) View.VISIBLE else View.GONE
    }

    // What the stage asks

    override fun tapped() {
        val on = !bars.shown
        bars.show(on, animate = true)
        phoneBars(on)
        placeMessages()
    }

    private fun phoneBars(on: Boolean) {
        val window = activity.window.insetsController ?: return
        window.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) window.show(WindowInsets.Type.systemBars())
        else window.hide(WindowInsets.Type.systemBars())
    }

    override fun turned(by: Int) {
        val shown = album ?: return
        shown.move(by)
        forwards = by > 0
        byTap = false
        unplayable = null
        stopVideo()
        cannot(false)
        openedAt = 0
        val ready = pages.page(shown.current)?.sharp != null
        if (ready) Perf.log("swipe ready=yes sharp=0" + memory())
        swipedAt = if (ready) 0 else Perf.now()
        want()
        describe()
        source?.reveal?.invoke(shown.current)
    }

    override fun closed() = close()

    override fun still(box: Box?) {
        videoBox = box
        stage.removeCallbacks(placeVideo)
        if (box == null) {
            if (alone == null) slot?.pane?.visibility = View.INVISIBLE
            stage.covered = false
        } else {
            // Not at once: this can come during layout.
            stage.post(placeVideo)
        }
    }

    private val placeVideo = Runnable {
        val box = videoBox
        val path = album?.current
        if (box == null || path == null || !showing || path == unplayable) return@Runnable
        val made = video()
        made.place(box)
        made.pane.visibility = View.VISIBLE
        stage.covered = true
        if (videoPath == path) return@Runnable
        made.pane.stop()
        videoPath = path
        if (byTap) made.pane.play(path.toByteArray()) else made.pane.arrive(path.toByteArray())
        byTap = false
    }

    /** The video's view and controls, made for the first video. */
    private fun video(): VideoSlot = slot ?: VideoSlot(activity, VideoPane(activity), stage).also {
        slot = it
        controls = VideoControls(activity, it.pane)
        it.pane.visibility = View.INVISIBLE
        it.pane.onTap = ::tapped
        it.pane.onFailed = ::videoFailed
        it.pane.onSize = ::videoSized
        holder.addView(it, FrameLayout.LayoutParams(0, 0))
    }

    private fun stopVideo() {
        stage.removeCallbacks(placeVideo)
        videoBox = null
        videoPath = null
        stage.covered = false
        slot?.pane?.let {
            it.stop()
            it.visibility = View.INVISIBLE
        }
    }

    private fun videoFailed() {
        unplayable = videoPath
        // No play mark on its picture from now on.
        videoPath?.let(pages::page)?.failed = true
        slot?.pane?.visibility = View.INVISIBLE
        stage.covered = false
        bars.extra(null)
        cannot(true)
    }

    /** Without a preview, the video is the first to say what shape it is. */
    private fun videoSized(width: Int, height: Int) {
        val page = videoPath?.let(pages::page) ?: return
        if (page.picture != null || height <= 0) return
        page.ratio = width.toFloat() / height
        stage.current()
    }

    // Actions

    private fun share() {
        file?.let { files.share(listOf(it)) }
    }

    private fun openWith() {
        file?.let { files.openWith(it) }
    }

    /** What the bar has no room for. */
    private fun more() {
        val bytes = file ?: return
        if (views.sheetShown) return
        val name = String(nameIn(bytes), Charsets.UTF_8)
        val entries = arrayListOf(views.sheetItem(R.string.open_with, R.drawable.ic_more, action = ::openWith))
        // A copy is no file of the user's to keep the path of.
        val copy = isArchiveCopy(activity, bytes) || isIncomingCopy(activity, bytes)
        if (!copy && AlikeList.offered(activity, bytes)) {
            entries += views.sheetItem(R.string.more_like_this, R.drawable.ic_search) {
                browser.showAlike(bytes, ::close)
            }
        }
        if (!copy && !Modes.active) {
            entries += views.sheetItem(R.string.add_to_collection, R.drawable.ic_collection) {
                browser.home.collections.offer(listOf(bytes))
            }
        }
        views.sheets.menu(activity.getString(R.string.more), About(iconFor(name), name), entries)
    }

    private fun markCopy(path: ByteArray) = bars.inArchive(
        isArchiveCopy(activity, path), copyOrigin(path) != null, isIncomingCopy(activity, path))

    private fun keep() {
        file?.let { Modes.saveCopy?.invoke(it) }
    }

    /** Another app has changed [path]: what is on show of it is read again. */
    fun reread(path: ByteArray) {
        if (!showing) return
        val single = alone
        if (single != null) {
            if (!single.contentEquals(path)) return
            when (content) {
                is PdfContent -> openAlone(single, PdfContent(activity), source)
                is TextContent -> openAlone(single, TextContent(activity), source)
                else -> openVideo(single, source)
            }
            return
        }
        if (album?.current != String(path, Charsets.UTF_8)) return
        stopVideo()
        pages.clear()
        want()
        stage.replaced()
        describe()
    }

    private fun extract() {
        val origin = file?.let(::copyOrigin) ?: return
        // What follows, progress and perhaps a password, is over the list.
        close()
        actions.archive.extractCopied(origin)
    }

    private fun delete() {
        val bytes = file ?: return
        fun trash() {
            actions.results.run(
                Plan(OpKind.TRASH, listOf(bytes), listOf(nameIn(bytes)), listOf(false)))
        }
        val asked = actions.openCleanup?.confirmDelete(listOf(bytes), null) {
            if (showing && file?.contentEquals(bytes) == true) trash()
        }
        if (asked != true) trash()
    }

    /** Files have left or come back, by an operation of ours. Keys as [keyOf] makes them. */
    fun filesChanged(removed: Set<String>, written: Set<String>) {
        if (!showing) return
        alone?.let {
            if (keyOf(it) in removed) close()
            return
        }
        val shown = album ?: return
        val now = shown.current
        for (gone in removed) {
            if (!shown.remove(String(gone.toByteArray(Charsets.ISO_8859_1)))) return close()
        }
        for (back in written) shown.restore(String(back.toByteArray(Charsets.ISO_8859_1)))
        if (shown.current != now) {
            stopVideo()
            want()
            stage.replaced()
            source?.reveal?.invoke(shown.current)
        }
        describe()
    }

    private fun details() {
        val bytes = file ?: return
        if (views.sheetShown) return
        val origin = copyOrigin(bytes)
        val size = album?.current?.let { pages.page(it)?.size } ?: -1
        val handedOver = isIncomingCopy(activity, bytes)
        // A copy of another app's file is nowhere the user can go.
        val place = if (handedOver) null else origin?.place ?: bytes
        // Looked up first, so that nothing in the sheet moves.
        Titles.ask(activity, root, bytes.takeIf { !handedOver }) { title ->
            if (!showing || file?.contentEquals(bytes) != true || views.sheetShown) return@ask
            val offered = !isArchiveCopy(activity, bytes) && AlikeList.offered(activity, bytes)
            val like: ((ByteArray) -> Unit)? = { path: ByteArray ->
                browser.showAlike(path) {
                    views.hideSheet()
                    close()
                }
            }.takeIf { offered }
            val details = Details(activity, root, files, { folder ->
                close()
                browser.openFolder(folder)
            }, views::say, listOf(Detailed(bytes, false, size, place, parentPath(bytes).isNotEmpty())),
                false, views::hideSheet, { path ->
                    close()
                    browser.showInFolder(path)
                }, title, like)
            views.sheets.custom(activity.getString(R.string.details), details.view, details::stop)
        }
    }

    /** The app's message stands just over the bottom bar, or at the foot without it. */
    private fun placeMessages() {
        if (!showing) return
        views.messagesAbove(if (bars.shown) bars.bottom.height else 0)
        content?.insets(bars.top.height, maxOf(bars.bottom.height, keyboard))
    }

    // The activity's life

    fun running(on: Boolean) {
        if (showing) stage.running(on)
    }

    fun trim() {
        pages.trim()
        stage.trim()
    }

    fun destroy() {
        releaseContent()
        stage.stop()
        pages.stop()
    }

    private companion object {
        const val LIGHT = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    }
}
