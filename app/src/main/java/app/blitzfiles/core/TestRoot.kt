package app.blitzfiles.core

import android.app.Activity
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.widget.TextView
import app.blitzfiles.BuildConfig
import app.blitzfiles.R
import app.blitzfiles.design.Style

/**
 * The app's one storage root: the phone's internal storage, or in a test build (-PtestRoot) the
 * folder compiled in. The native library holds a test build to the same folder by itself.
 */
fun storageRootPath(): String =
    BuildConfig.TEST_ROOT.ifEmpty { Environment.getExternalStorageDirectory().absolutePath }

/** Whether a test build must leave out [length] chars of [path]. Always false otherwise. */
fun outsideTestRoot(path: CharArray, length: Int): Boolean {
    val root = BuildConfig.TEST_ROOT
    if (root.isEmpty()) return false
    if (length <= root.length || path[root.length] != '/') return true
    return root.indices.any { path[it] != root[it] }
}

/** A test build's label, to go at the top of a screen. Null otherwise. */
fun Activity.testBanner(): View? {
    if (BuildConfig.TEST_LABEL.isEmpty()) return null
    setTitle(BuildConfig.TEST_LABEL)
    return TextView(this).apply {
        text = BuildConfig.TEST_LABEL
        tag = "testbar"
        textSize = Style.DETAIL
        typeface = Style.BOLD
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(getColor(R.color.spark))
        setTextColor(getColor(R.color.on_spark))
    }
}
