package app.blitzfiles

import app.blitzfiles.volumes.VolumeWatch
import app.blitzfiles.core.Volumes
import app.blitzfiles.view.Opener
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Parcelable
import android.view.MotionEvent
import android.view.View
import app.blitzfiles.browse.BackNavigation
import app.blitzfiles.browse.Browser
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.browse.HOME
import app.blitzfiles.browse.ListPane
import app.blitzfiles.browse.Lister
import app.blitzfiles.browse.Menus
import app.blitzfiles.browse.Startup
import app.blitzfiles.browse.TopBar
import app.blitzfiles.browse.permissionScreen
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.RefreshRate
import app.blitzfiles.core.SearchIndex
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.design.Fonts
import app.blitzfiles.design.LayoutAudit
import app.blitzfiles.design.Motion
import app.blitzfiles.design.TestWindow
import app.blitzfiles.design.onNextFrameCommitted
import app.blitzfiles.home.HomeScreen
import app.blitzfiles.home.HomeStore
import app.blitzfiles.home.MapModel
import app.blitzfiles.home.takeMadeUpStorage
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.FileActions
import app.blitzfiles.ops.Operations
import app.blitzfiles.ops.Session
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.Thumbnails
import app.blitzfiles.search.Search

private const val STATE_DIR = "dir"
private const val STATE_SCROLL = "scroll"
private const val STATE_SETTINGS = "settings"

/** The app's one screen: its life cycle, and the parts that are put together for it. */
class MainActivity : Activity() {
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

    private val refreshRate = RefreshRate(this) { browsing && pane.scrolling }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // As early as it can be: the first frame waits for whatever is left of reading it.
        Fonts.load(base.applicationContext ?: base)
        if (Build.VERSION.SDK_INT < 31) Prefs.themeOverride(base)?.let(::applyOverrideConfiguration)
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
            actions.selection.resumed()
            opener.viewer?.running(true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeMadeUpStorage(intent)
        Volumes.takePretend(intent)
    }

    /** Rotated, unfolded or resized: the same views, laid out again. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Turning the phone brings the phone's own numbers back.
        if (BuildConfig.TEST_LABEL.isNotEmpty()) TestWindow.apply(this)
        if (browsing) views.resized()
    }

    override fun onPause() {
        if (browsing) {
            actions.selection.settle()
            opener.viewer?.running(false)
        }
        // Leaving while something runs: the last moment at which the service may be started.
        Operations.running?.let { OpService.begin(applicationContext, it) }
        super.onPause()
    }

    override fun onStop() {
        if (browsing) opener.stopped()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (browsing) opener.viewer?.trim()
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
        if (browsing) {
            // What a sheet was still reading stops with it.
            views.hideSheet()
            search.stop()
            browser.stop()
            SearchIndex.onChange = null
            volumes.stop()
            HomeStore.onChange = null
            actions.destroy()
            opener.destroy()
            if (isFinishing) HomeStore.cancel()
            Motion.reset()
        }
        super.onDestroy()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        refreshRate.touch(event)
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
        search.watchField(refreshRate::typed)
        SearchIndex.onChange = {
            search.forgetStats()
            search.rerun()
        }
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
        back = BackNavigation(this, views, browser, search, menus, actions, opener, ::leave)

        lister.check = browser::check
        pane.loading.onRead = search::read
        pane.actions = actions
        pane.opener = opener
        files.inBlitz = opener::openFile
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
