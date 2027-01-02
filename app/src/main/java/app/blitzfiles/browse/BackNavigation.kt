package app.blitzfiles.browse

import app.blitzfiles.view.Opener
import android.app.Activity
import android.os.Build
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.blitzfiles.ops.Actions
import app.blitzfiles.ops.Session
import app.blitzfiles.search.Search

/** What Back closes or leaves, and telling the system whether the app takes it. */
class BackNavigation(
    private val activity: Activity,
    private val views: BrowserViews,
    private val browser: Browser,
    private val search: Search,
    private val menus: Menus,
    private val actions: Actions,
    private val opener: Opener,
    /** Back with nothing left to leave: what the system does by itself. */
    private val leave: () -> Unit,
) {
    /** An [OnBackInvokedCallback] from Android 13 on, and whether the system has it. */
    private var backCallback: Any? = null
    private var takesBack = false

    init {
        followBack()
    }

    /** Android 13 on says back through a callback, and 14 on says how far the gesture is. */
    private fun followBack() {
        if (Build.VERSION.SDK_INT < 33) return
        backCallback = if (Build.VERSION.SDK_INT < 34) {
            OnBackInvokedCallback { back() }
        } else {
            object : OnBackAnimationCallback {
                override fun onBackProgressed(backEvent: BackEvent) {
                    if (goesUp()) views.dragContent(backEvent.progress)
                }

                override fun onBackCancelled() {
                    views.settleContent()
                }

                override fun onBackInvoked() {
                    views.settleContent()
                    back()
                }
            }
        }
    }

    fun sync() {
        if (Build.VERSION.SDK_INT < 33) return
        val callback = backCallback as OnBackInvokedCallback? ?: return
        val wanted = collectionsPicked || opener.showing || views.sheetShown || actions.naming.naming || actions.selection.selecting || actions.bin.inBin ||
            actions.selection.picking || actions.review?.showing == true || actions.openCleanup?.handlesBack == true || views.pageShown || search.searching || browser.target.isNotEmpty()
        if (wanted == takesBack) return
        takesBack = wanted
        if (wanted) {
            activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        } else {
            activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
        }
    }

    private val collectionsPicked
        get() = browser.showingCollections && Session.collectionsPicked.isNotEmpty()

    /** Whether back now leaves a folder. */
    private fun goesUp() = browser.target.isNotEmpty() && actions.review?.showing != true && !views.sheetShown && !opener.showing &&
        !actions.naming.naming && !actions.selection.selecting && !actions.bin.inBin && !collectionsPicked && !views.pageShown && !search.searching &&
        !browser.canReturn &&
        actions.openCleanup?.showing != true

    fun back() {
        when {
            views.sheetShown -> views.cancelSheet()
            opener.showing -> opener.close()
            actions.review?.showing == true -> actions.review?.back()
            actions.naming.naming -> actions.naming.cancelNaming()
            actions.selection.selecting -> actions.selection.dismiss()
            actions.bin.inBin -> actions.bin.backInBin()
            collectionsPicked -> browser.home.collectionsScreen.clearSelection()
            actions.selection.picking ->
                if (browser.target.isNotEmpty()) browser.goBack()
                else actions.picker.cancelPick()
            views.pageShown -> menus.closeSettings()
            browser.canReturn -> browser.returnFromShow()
            search.searching -> search.close(restoreFolder = true)
            actions.openCleanup?.handlesBack == true -> actions.cleanup.back()
            browser.target.isNotEmpty() -> browser.goBack()
            else -> leave()
        }
    }
}
