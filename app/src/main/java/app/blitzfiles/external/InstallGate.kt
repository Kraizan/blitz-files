package app.blitzfiles.external

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.design.Choice

/** Android lets an app open APK files only once the user has said so in its settings. */
object InstallGate {
    /** True if the installer may be opened; otherwise says what to do, and leads there. */
    fun allowed(activity: Activity, views: BrowserViews): Boolean {
        if (activity.packageManager.canRequestPackageInstalls()) return true
        views.sheets.ask(
            activity.getString(R.string.install_title), null,
            activity.getString(R.string.install_message),
            Choice(activity.getString(R.string.install_settings)) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")))
                } catch (e: ActivityNotFoundException) {
                    views.say(R.string.install_no_settings)
                }
            })
        return false
    }
}
