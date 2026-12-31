package app.blitzfiles.apps

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.view.WindowInsets
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.StringRes
import app.blitzfiles.BuildConfig
import app.blitzfiles.R
import app.blitzfiles.core.Work
import app.blitzfiles.design.Choice
import app.blitzfiles.design.LayoutAudit
import app.blitzfiles.design.Sheets
import app.blitzfiles.design.TestWindow
import app.blitzfiles.design.prepare

private const val UNINSTALL = 1
private const val STATE_SELECTED = "selected"
private const val STATE_QUEUE = "queue"
private const val STATE_VISITED = "visited"
private const val STATE_ASKED = "asked"

/**
 * "Unused apps". A screen of its own, so that nothing of it is made until it is asked for, and
 * so that Android's settings and dialogs return to it.
 */
class AppsActivity : Activity(), AppActions {
    private lateinit var views: AppsViews
    private lateinit var sheets: Sheets
    private val chosen = LinkedHashSet<String>()
    /** Still to be uninstalled; Android's dialog is up for the first. */
    private val queue = ArrayList<String>()
    /** Whose page in Android's settings was opened last. */
    private var visited: String? = null
    /** Whether the sheet about usage access has been shown by itself. */
    private var asked = false
    private var accessSheet = false
    private val icons = HashMap<String, Drawable>()
    private var iconsRead = false
    private var justCreated = true
    private var backCallback: OnBackInvokedCallback? = null
    private var takesBack = false
    private val listener: () -> Unit = { show() }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        prepare(base)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (BuildConfig.TEST_LABEL.isNotEmpty()) {
            TestWindow.apply(this)
            LayoutAudit.watch(this) { "apps" }
        }
        state?.run {
            getStringArrayList(STATE_SELECTED)?.let(chosen::addAll)
            getStringArrayList(STATE_QUEUE)?.let(queue::addAll)
            visited = getString(STATE_VISITED)
            asked = getBoolean(STATE_ASKED)
        }
        window.setDecorFitsSystemWindows(false)
        views = AppsViews(this, this,
            onPeriod = { UnusedStore.setPeriod(this, it) },
            onSelectAll = {
                UnusedStore.split(this).unused.forEach { chosen.add(it.name) }
                show()
            },
            onClear = {
                chosen.clear()
                show()
            },
            onUninstall = { uninstall(chosen.toList()) })
        sheets = Sheets(this, views.root, views.column)
        setContentView(if (BuildConfig.TEST_LABEL.isNotEmpty()) {
            TestWindow.wrap(this, views.root)
        } else views.root)
        views.root.setOnApplyWindowInsetsListener { _, insets ->
            views.inset(insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()))
            WindowInsets.CONSUMED
        }
        views.root.viewTreeObserver.addOnPreDrawListener {
            followBack()
            true
        }
        UnusedStore.onScreen = listener
        // Read by the row just before; only a screen Android has brought back finds nothing.
        if (UnusedStore.apps == null) UnusedStore.refresh(this, afresh = true)
        show()
    }

    override fun onResume() {
        super.onResume()
        if (justCreated) {
            justCreated = false
            return
        }
        // Back from Android's settings or dialog: access may have been given or taken.
        val was = UnusedStore.allowed
        Work.stat.execute {
            val now = UsageAccess.allowed(applicationContext)
            Work.main.post {
                if (isDestroyed) return@post
                // Null while the first read is under way, which looks for itself.
                if (was == null) return@post
                if (now == was) {
                    if (now) UnusedStore.recheck(this, visited)
                    return@post
                }
                if (now) {
                    sheets.dismiss()
                    views.showLooking()
                }
                UnusedStore.refresh(this, afresh = true)
            }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putStringArrayList(STATE_SELECTED, ArrayList(chosen))
        out.putStringArrayList(STATE_QUEUE, queue)
        out.putString(STATE_VISITED, visited)
        out.putBoolean(STATE_ASKED, asked)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (BuildConfig.TEST_LABEL.isNotEmpty()) TestWindow.apply(this)
        views.root.requestApplyInsets()
        sheets.resized()
        show()
    }

    override fun onDestroy() {
        if (UnusedStore.onScreen === listener) UnusedStore.onScreen = null
        sheets.dismiss()
        super.onDestroy()
    }

    private fun show() {
        val allowed = UnusedStore.allowed
        if (UnusedStore.apps == null && allowed != false) return views.showLooking()
        if (allowed == false) {
            chosen.clear()
            views.showNoAccess(::askAccess)
            if (!asked) askAccess()
            return
        }
        if (accessSheet) sheets.dismiss()
        accessSheet = false
        val split = UnusedStore.split(this)
        val listed = split.unused + split.unrecorded
        // Another period, or an app that has gone: what isn't listed isn't selected.
        chosen.retainAll(listed.mapTo(HashSet()) { it.name })
        views.showApps(split, UnusedStore.period(this),
            chosen.size, listed.filter { it.name in chosen }.sumOf { maxOf(0, it.bytes) })
        readIcons(listed)
    }

    /** Icons come after the list, off the main thread, each once. */
    private fun readIcons(listed: List<InstalledApp>) {
        val missing = listed.map { it.name }.filter { it !in icons }
        if (missing.isEmpty() || iconsRead) return
        iconsRead = true
        val packages = applicationContext.packageManager
        Work.stat.execute {
            val read = missing.mapNotNull { name ->
                runCatching { name to packages.getApplicationIcon(name) }.getOrNull()
            }
            Work.main.post {
                iconsRead = false
                if (isDestroyed || read.isEmpty()) return@post
                icons.putAll(read)
                views.redraw()
            }
        }
    }

    private fun askAccess() {
        asked = true
        accessSheet = true
        sheets.ask(getString(R.string.usage_title), null, getString(R.string.usage_message),
            Choice(getString(R.string.usage_settings)) {
                if (!UsageAccess.openSettings(this)) say(R.string.usage_no_settings)
            })
    }

    private fun say(@StringRes message: Int) {
        accessSheet = false
        sheets.ask(getString(R.string.unused_apps), null, getString(message),
            dismissal = R.string.close)
    }

    override fun selected(name: String) = name in chosen

    override val selecting get() = chosen.isNotEmpty()

    override fun icon(name: String) = icons[name]

    override fun tapped(app: InstalledApp) {
        if (selecting) return toggle(app)
        visited = app.name
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", app.name, null)))
        } catch (e: ActivityNotFoundException) {
            say(R.string.no_app_info)
        }
    }

    override fun toggle(app: InstalledApp) {
        if (!chosen.remove(app.name)) chosen.add(app.name)
        show()
    }

    override fun uninstall(app: InstalledApp) = uninstall(listOf(app.name))

    private fun uninstall(names: List<String>) {
        if (names.isEmpty()) return
        val start = {
            queue.clear()
            queue.addAll(names)
            next()
        }
        // Each time: an authenticator can't be told from other apps, and its codes don't come back.
        accessSheet = false
        sheets.ask(getString(R.string.uninstall_data_title), null,
            getString(R.string.uninstall_data_message),
            Choice(getString(R.string.uninstall_go_on)) { start() })
    }

    /** Android's own dialog for the first in line: the user says yes or no to each. */
    private fun next() {
        val name = queue.firstOrNull() ?: return
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(Intent.ACTION_DELETE, Uri.fromParts("package", name, null))
                    // The answer then comes once the app has gone, not when the dialog has.
                    .putExtra(Intent.EXTRA_RETURN_RESULT, true),
                UNINSTALL)
        } catch (e: ActivityNotFoundException) {
            queue.clear()
            say(R.string.no_uninstaller)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != UNINSTALL) return
        val name = queue.removeFirstOrNull() ?: return
        // Whatever the dialog answers, what counts is whether the app is still there.
        Work.stat.execute {
            val still = AppReader.installed(applicationContext, name)
            Work.main.post {
                if (isDestroyed) return@post
                chosen.remove(name)
                if (still) show() else UnusedStore.remove(this, name)
                next()
            }
        }
    }

    /** Back closes a sheet, then ends selecting; else Android leaves the screen by itself. */
    private fun followBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val wanted = sheets.showing || selecting
        if (wanted == takesBack) return
        takesBack = wanted
        val callback = backCallback ?: OnBackInvokedCallback { back() }.also { backCallback = it }
        if (wanted) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
        }
    }

    private fun back(): Boolean {
        when {
            sheets.showing -> sheets.dismiss()
            selecting -> {
                chosen.clear()
                show()
            }
            else -> return false
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (!back()) super.onBackPressed()
    }
}
