package app.blitzfiles.apps

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.autofill.AutofillManager
import android.view.inputmethod.InputMethodManager

/**
 * Apps that work without being opened, or that the phone leans on, which are never offered. Each
 * is told by a role it holds, never by its name. Android doesn't say without a further permission
 * which apps have a widget on screen, and no role marks an authenticator.
 */
fun keptApps(context: Context): Set<String> {
    val packages = context.packageManager
    val kept = HashSet<String>()
    kept.add(context.packageName)

    // A phone that lacks one of these, or refuses to say, must not fail the rest.
    fun add(read: () -> Iterable<String?>) {
        runCatching { read().forEach { if (it != null) kept.add(it) } }
    }

    fun opens(intent: Intent) = add {
        listOf(packages.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName)
    }

    /** A setting that lists components, as "package/class:package/class". */
    fun enabled(setting: String) = add {
        Settings.Secure.getString(context.contentResolver, setting).orEmpty()
            .split(':').filter { it.isNotEmpty() }.map { it.substringBefore('/') }
    }

    opens(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
    opens(Intent(Intent.ACTION_VIEW, Uri.parse("http://"))
        .addCategory(Intent.CATEGORY_BROWSABLE))
    add { listOf(context.getSystemService(TelecomManager::class.java).defaultDialerPackage) }
    add { listOf(Telephony.Sms.getDefaultSmsPackage(context)) }
    // Every enabled keyboard, not only the one in front: each is there to be switched to.
    add {
        context.getSystemService(InputMethodManager::class.java).enabledInputMethodList
            .map { it.packageName }
    }
    enabled(Settings.Secure.DEFAULT_INPUT_METHOD)
    enabled(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    enabled("enabled_notification_listeners")
    add {
        context.getSystemService(DevicePolicyManager::class.java).activeAdmins.orEmpty()
            .map { it.packageName }
    }
    add {
        packages.queryIntentServices(Intent(VpnService.SERVICE_INTERFACE), 0)
            .map { it.serviceInfo.packageName }
    }
    // The password manager that fills in forms.
    add {
        listOf(context.getSystemService(AutofillManager::class.java)
            ?.autofillServiceComponentName?.packageName)
    }
    return kept
}
