package app.blitzfiles.external

import android.app.UiModeManager
import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.os.Build
import android.os.ParcelFileDescriptor
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.THEME_DARK
import app.blitzfiles.core.THEME_LIGHT
import java.io.File

/**
 * What is backed up is in res/xml. This only applies the chosen theme after a restore, since
 * Android keeps that choice outside the settings file.
 */
class Restore : BackupAgent() {
    override fun onBackup(
        oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?,
    ) {}

    override fun onRestore(data: BackupDataInput?, version: Int, newState: ParcelFileDescriptor?) {}

    override fun onRestoreFinished() {
        val theme = Prefs.theme(this)
        if (theme != THEME_LIGHT && theme != THEME_DARK) return
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(UiModeManager::class.java).setApplicationNightMode(
                    if (theme == THEME_DARK) UiModeManager.MODE_NIGHT_YES
                    else UiModeManager.MODE_NIGHT_NO)
            } else {
                File(noBackupFilesDir, "theme").writeBytes(byteArrayOf(theme.toByte()))
            }
        } catch (e: Exception) {
            // The settings show the choice, and choosing it again applies it.
        }
    }
}
