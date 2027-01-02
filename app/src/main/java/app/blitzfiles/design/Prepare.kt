package app.blitzfiles.design

import android.content.Context
import android.os.Build
import android.view.ContextThemeWrapper
import app.blitzfiles.core.Prefs

/** What every screen of the app does with [base] as it is attached. */
fun ContextThemeWrapper.prepare(base: Context) {
    if (Build.VERSION.SDK_INT < 31) Prefs.themeOverride(base)?.let(::applyOverrideConfiguration)
}
