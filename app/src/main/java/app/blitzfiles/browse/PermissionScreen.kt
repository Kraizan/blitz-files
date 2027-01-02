package app.blitzfiles.browse

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space as Gap
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.core.testBanner
import app.blitzfiles.design.Look
import app.blitzfiles.design.MATCH
import app.blitzfiles.design.Space
import app.blitzfiles.design.StorageBar
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.WRAP
import app.blitzfiles.design.dp
import app.blitzfiles.design.style
import app.blitzfiles.design.textButton
import app.blitzfiles.home.StoragePart

/** The button's least height, dp. */
private const val BUTTON_HIGH = 52
/** The picture's shares of a made-up storage: videos, apps, images, audio, other, documents. */
private val SHARES = longArrayOf(26, 18, 16, 8, 6, 4)
private const val OF = 100L


/**
 * The app's name and home's storage bar at the top, and what is asked at the bottom, under
 * the thumb. The button stays; the rest scrolls where the window is short or the text large.
 */
fun permissionScreen(activity: Activity): View = LinearLayout(activity).apply {
    orientation = LinearLayout.VERTICAL
    val window = activity.resources.configuration
    // It all stops growing wider, on the screen's centre line.
    val side = activity.dp(Space.EDGE + Space.side(window.screenWidthDp))
    val edge = activity.dp(Space.EDGE)
    setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        view.setPadding(side + bars.left, bars.top, side + bars.right, edge + bars.bottom)
        WindowInsets.CONSUMED
    }
    val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, edge, 0, edge)
    }
    activity.testBanner()?.let(column::addView)
    column.addView(TextView(activity).apply {
        style(TextStyle.SCREEN_TITLE)
        isAccessibilityHeading = true
        text = activity.getString(R.string.app_name)
    })
    column.addView(StorageBar(activity).apply {
        show(SHARES, IntArray(SHARES.size) { StoragePart.entries[it].color }, OF)
    }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = edge })
    column.addView(Gap(activity), LinearLayout.LayoutParams(MATCH, 0, 1f))
    column.addView(TextView(activity).apply {
        setText(R.string.permission_message)
        style(TextStyle.BODY_SOFT)
        setPadding(0, edge, 0, 0)
    })
    addView(ScrollView(activity).apply {
        isFillViewport = true
        addView(column)
    }, LinearLayout.LayoutParams(MATCH, 0, 1f))
    addView(activity.textButton(activity.getString(R.string.permission_button), Look.FILLED) {
        val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            .setData(Uri.fromParts("package", activity.packageName, null))
        try {
            activity.startActivity(own)
        } catch (e: ActivityNotFoundException) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }.apply {
        minHeight = activity.dp(BUTTON_HIGH)
    }, LinearLayout.LayoutParams(MATCH, WRAP))
}
