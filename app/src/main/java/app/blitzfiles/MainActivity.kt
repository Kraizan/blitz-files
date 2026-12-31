package app.blitzfiles

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Environment
import android.os.Parcelable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import app.blitzfiles.browse.BackNavigation
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.FolderSizes
import app.blitzfiles.browse.HOME
import app.blitzfiles.browse.ListPane
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.Menus
import app.blitzfiles.browse.Startup
import app.blitzfiles.browse.TopBar
import app.blitzfiles.browse.permissionScreen
import app.blitzfiles.cleanup.CleanupJob
import app.blitzfiles.cleanup.CleanupStore
import app.blitzfiles.collections.Collections
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.RefreshRate
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.core.indexFile
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.design.LayoutAudit
import app.blitzfiles.design.Motion
import app.blitzfiles.design.TestWindow
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.design.prepare
import app.blitzfiles.documents.IdleReading
import app.blitzfiles.documents.ReadJob
import app.blitzfiles.external.Edited
import app.blitzfiles.external.InstallGate
import app.blitzfiles.external.Modes
import app.blitzfiles.home.HomeScreen
import app.blitzfiles.home.HomeStore
import app.blitzfiles.home.MapModel
import app.blitzfiles.home.takeMadeUpStorage
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.ops.Operations
import app.blitzfiles.ops.Screen
import app.blitzfiles.ops.Session
import app.blitzfiles.preview.PictureHolder
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.Thumbnails
import app.blitzfiles.search.Search
import app.blitzfiles.view.Opener
import app.blitzfiles.volumes.VolumeWatch

/** After the first screen, before the reading job is asked for. */
private const val JOB_DELAY_MS = 6_000L
private const val STATE_DIR = "dir"
private const val STATE_SCROLL = "scroll"
private const val STATE_SETTINGS = "settings"

/** The app's one screen: its life cycle, and the parts that are put together for it. */
open class MainActivity : Activity() {
    /** What the screen is made of, for a request from another app. */
    protected class Parts(
        val views: BrowserViews, val actions: Actions, val browser: Browser, val opener: Opener,
    )

    protected val parts get() = Parts(views, actions, browser, opener)

    /** Another screen of the same process has taken over what is shared. */
    var superseded = false

    /** The parts are there and on screen. */
    protected open fun ready() {}

    private lateinit var root: ByteArray
    /** Where browsing begins. */
    private lateinit var first: ByteArray
    private var browsing = false
    private var justCreated = false

    // The parts, once there is access to storage.
    private lateinit var views: BrowserViews
    private lateinit var actions: Actions
    private lateinit var pane: ListPane
    private lateinit var lister: Lister
    private lateinit var browser: Browser
    private lateinit var search: Search
    private lateinit var home: HomeScreen
    private lateinit var topBar: TopBar
    private lateinit var menus: Menus
    private lateinit var startup: Startup
    private lateinit var back: BackNavigation
    private lateinit var opener: Opener
    private lateinit var volumes: VolumeWatch
    /** Reads documents while Blitz is left alone; none in another app's process. */
    private var idle: IdleReading? = null

    private val refreshRate = RefreshRate(this) { browsing && pane.scrolling }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        prepare(base)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        justCreated = savedInstanceState == null
        if (BuildConfig.TEST_LABEL.isNotEmpty()) {
            TestWindow.apply(this)
            LayoutAudit.watch(this, ::screenName)
            Motion.switchedOn = !intent.getBooleanExtra("noMotion", false)
        }
        Motion.window = window
        // The first frame's numbers and map, while the views are made.
        // Starts reading the settings file off this thread.
        Prefs.preload(this)
        window.setDecorFitsSystemWindows(false)
        root = storageRootPath().toByteArray()
        first = savedInstanceState?.getByteArray(STATE_DIR) ?: HOME
        takeMadeUpStorage(intent)
        Volumes.takePretend(intent)
        if (allowedAccess()) {
            if (first.isEmpty()) {
                val reading = HomeStore.preload(this)
                // Already read, as by a test build's made-up numbers or an earlier activity.
                if (reading != null) MapModel.preload(this, reading::get)
                else MapModel.preload(this) { HomeStore.data }
            }
            startBrowsing()
            savedInstanceState?.let(::restore)
            actions.bin.reopenBin()
        } else {
            // Waiting for the user would make the cold start time meaningless.
            Perf.takeColdStart()
            setContentView(permissionScreen(this))
        }
    }

    override fun setContentView(view: View) = super.setContentView(
        if (BuildConfig.TEST_LABEL.isNotEmpty()) TestWindow.wrap(this, view) else view)

    /** For the layout audit. Never a folder's name. */
    private fun screenName() = when {
        !browsing -> "permission"
        views.sheetShown -> "sheet"
        opener.showing -> "viewer"
        Session.binOpen -> "bin"
        views.pageShown -> "settings"
        search.searching -> "search"
        views.homeShown -> "home"
        else -> "folder"
    }

    /** A test build started with --ez noAccess true acts as if the permission were not given. */
    private fun allowedAccess(): Boolean {
        if (BuildConfig.TEST_LABEL.isNotEmpty() && intent.getBooleanExtra("noAccess", false)) {
            return false
        }
        return Environment.isExternalStorageManager()
    }

    override fun onStart() {
        super.onStart()
        Screen.started++
        CleanupStore.pause(false)
        // A first start says it after the first frame, in Startup.
        if (!browsing) return
        browser.visible(true)
        if (!justCreated) actions.results.seen()
        else if (Operations.finished != null) actions.results.renderStatus()
    }

    override fun onResume() {
        super.onResume()
        // onCreate has just done all this, and the first frame is waiting.
        if (justCreated) {
            justCreated = false
            return
        }
        val allowed = allowedAccess()
        if (allowed && !browsing) {
            startBrowsing()
        } else if (!allowed && browsing) {
            recreate()
        } else if (allowed && browsing) {
            if (startup.started) home.refresh()
            search.forgetStats()
            FolderSizes.outdatedAll()
            // Behind the first frame back, and off this thread: other apps may have changed
            // anything.
            SearchIndex.resumed(indexFile(), root)
            // What has changed by name is found by the walk, which then tells [idle].
            if (startup.started) idle?.resume()
            CleanupStore.resume(this)
            if (CleanupStore.open) CleanupStore.prune { if (!isDestroyed) browser.refresh() }
            else browser.refresh()
            actions.selection.resumed()
            Edited.returned {
                browser.refreshAfter(emptySet(), setOf(keyOf(it)))
                idle?.outdated()
                opener.viewer?.reread(it)
            }
            opener.viewer?.running(true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeMadeUpStorage(intent)
        Volumes.takePretend(intent)
        takeReadNow(intent)
    }

    /** A test build started with --ez readNow true runs the reading job at once. */
    private fun takeReadNow(intent: Intent) {
        if (BuildConfig.TEST_LABEL.isNotEmpty() && intent.getBooleanExtra("readNow", false)) {
            ReadJob.schedule(applicationContext, now = true)
        }
    }

    /** Rotated, unfolded or resized: the same views, laid out again. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Turning the phone brings the phone's own numbers back.
        if (BuildConfig.TEST_LABEL.isNotEmpty()) TestWindow.apply(this)
        if (browsing) views.resized()
    }

    override fun onPause() {
        idle?.pause()
        if (browsing) {
            actions.selection.settle()
            opener.viewer?.running(false)
        }
        // Leaving while something runs: the last moment at which the service may be started.
        Operations.running?.let { OpService.begin(applicationContext, it) }
        super.onPause()
    }

    override fun onStop() {
        Screen.started--
        CleanupStore.pause(true)
        if (browsing) {
            opener.stopped()
            browser.visible(false)
        }
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!browsing) return
        opener.viewer?.trim()
        // What can be made again goes once nothing is seen; what views show stays, so that
        // coming straight back draws as it was.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            Thumbnails.trim(HashSet<Thumbnails.Thumb>().also { heldUnder(views.root, it) })
        }
    }

    private fun heldUnder(view: View, into: MutableSet<Thumbnails.Thumb>) {
        if (view is PictureHolder) view.held?.let(into::add)
        if (view is ViewGroup) for (i in 0 until view.childCount) heldUnder(view.getChildAt(i), into)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putByteArray(STATE_DIR, if (browsing) browser.target else first)
        if (!browsing) return
        browser.saveScroll()
        search.save(outState)
        outState.putBoolean(STATE_SETTINGS, views.pageShown)
        browser.scrollState()?.let { outState.putParcelable(STATE_SCROLL, it) }
    }

    /** Puts back what a theme or font size change took with the old activity. */
    private fun restore(state: Bundle) {
        @Suppress("DEPRECATION")
        state.getParcelable<Parcelable>(STATE_SCROLL)?.let(browser::restoreScroll)
        if (state.getBoolean(STATE_SETTINGS)) menus.reopenSettings()
        search.restore(state)
    }

    override fun onDestroy() {
        refreshRate.stop()
        if (browsing && superseded) opener.destroy()
        if (browsing && !superseded) {
            // What a sheet was still reading stops with it.
            views.hideSheet()
            search.stop()
            browser.stop()
            SearchIndex.onChange = null
            volumes.stop()
            HomeStore.onChange = null
            Collections.onChange = null
            Collections.onFound = null
            idle?.pause()
            actions.destroy()
            opener.destroy()
            if (isFinishing) HomeStore.cancel()
            Motion.reset()
        }
        super.onDestroy()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        refreshRate.touch(event)
        idle?.touched(event)
        CleanupStore.touched()
        return super.dispatchTouchEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = if (browsing) back.back() else leave()

    private fun leave() {
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun startBrowsing() {
        browsing = true
        Thumbnails.resolver = applicationContext.contentResolver
        Thumbnails.app = applicationContext
        PlayMark.colours(getColor(R.color.play_disc), getColor(R.color.play_mark))
        makeParts()
        search.watchField {
            refreshRate.typed()
            idle?.typed()
            CleanupStore.touched()
        }
        SearchIndex.onChange = {
            search.forgetStats()
            search.rerun()
            idle?.outdated()
        }
        Collections.onChange = { home.readCollections() }
        Collections.onFound = home::found
        takeReadNow(intent)
        HomeStore.onChange = home::numbersChanged
        if (first.isEmpty()) {
            browser.showHome()
            setContentView(views.root)
            views.root.onNextFrameCommitted(startup::homeDrawn)
        } else {
            browser.start()
            topBar.update()
            setContentView(views.root)
        }
        actions.start()
        opener.resumeAudio()
        // Back is taken only while there is something to go back to, so that the system can show
        // where it leads otherwise. Whatever changes that also draws.
        views.root.viewTreeObserver.addOnPreDrawListener {
            back.sync()
            true
        }
        ready()
    }

    /** Makes each part with what it needs, then gives each what was made after it. */
    private fun makeParts() {
        views = BrowserViews(this,
            onLeaveSearch = { search.close(restoreFolder = true) },
            onPath = { dir, current -> browser.openPathPart(dir, current) },
            onMenu = { menus.showMenu() },
            onSort = { menus.showSort() },
            onGrid = { browser.toggleGrid() })
        val files = FileActions(this) { views.notes.say(it) }
        actions = Actions(this, views, root, files)
        pane = ListPane(this, views, root, files)
        lister = Lister(this, root, pane)
        browser = Browser(this, views, root, pane, lister, first)
        search = Search(this, views, root, pane, lister, browser, actions)
        opener = Opener(this, views, root, files, actions, browser)
        home = HomeScreen(this, views, root, files, browser, lister, search, actions, opener)
        topBar = TopBar(this, views, root, pane, browser, search, actions)
        menus = Menus(this, views, browser, lister, home, search, actions, topBar)
        startup = Startup(this, views, root, pane, search, actions, home)
        if (!Modes.active) {
            val reading = IdleReading(this) {
                opener.showing || pane.scrolling || Operations.running != null
            }
            idle = reading
            startup.onSettled = {
                reading.resume()
                Work.main.postDelayed({
                    Work.home.execute {
                        ReadJob.schedule(applicationContext)
                        CleanupJob.schedule(applicationContext)
                    }
                }, JOB_DELAY_MS)
            }
        }
        back = BackNavigation(this, views, browser, search, menus, actions, opener, ::leave)

        lister.check = browser::check
        pane.loading.onRead = search::read
        pane.actions = actions
        pane.opener = opener
        files.inBlitz = opener::openFile
        files.mayInstall = { InstallGate.allowed(this, views) }
        pane.browser = browser
        pane.lister = lister
        pane.search = search
        pane.topBar = topBar
        browser.actions = actions
        browser.search = search
        browser.topBar = topBar
        browser.home = home
        browser.startup = startup
        browser.back = back
        search.topBar = topBar
        search.menus = menus
        home.topBar = topBar
        home.startup = startup
        actions.connect(pane, lister, browser, search, topBar)
        volumes = VolumeWatch(this, views, browser, search, actions, topBar, home)
    }
}
