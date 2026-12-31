package app.blitzfiles.apps

import android.Manifest
import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.Settings

/** "Usage access": only the user can give it, in Android's settings. */
object UsageAccess {
    fun allowed(context: Context): Boolean {
        val mode = context.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        // Left at the default, it is the permission itself that says.
        if (mode != AppOpsManager.MODE_DEFAULT) return mode == AppOpsManager.MODE_ALLOWED
        return context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** Blitz's own page where the phone has one, else the list. False if it has neither. */
    fun openSettings(context: Context): Boolean = listOf(
        Uri.fromParts("package", context.packageName, null), null,
    ).any { own ->
        try {
            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, own))
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }
}
