package app.blitzfiles.core

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import app.blitzfiles.NativeCore
import app.blitzfiles.home.Category
import java.io.File
import java.util.Base64

const val THEME_SYSTEM = 0
const val THEME_LIGHT = 1
const val THEME_DARK = 2

const val SORT_NAME = 0
const val SORT_DATE = 1
const val SORT_SIZE = 2
const val SORT_TYPE = 3

/** How a folder is sorted. The numbers are the engine's. */
data class Order(val by: Int, val descending: Boolean) {
    /** The order listings already come in. */
    val isName get() = by == SORT_NAME && !descending
    /** Whether every entry has to be stat'ed first. */
    val needsStats get() = by == SORT_DATE || by == SORT_SIZE

    /** What choosing [next] in a list of sorts gives: choosing the current one reverses it. */
    fun choose(next: Int): Order =
        if (next == by) Order(by, !descending)
        // Newest and largest first.
        else Order(next, next == SORT_DATE || next == SORT_SIZE)

    companion object {
        val NAME = Order(SORT_NAME, false)
    }
}

/**
 * The settings, and each folder's sort and view. The file starts loading at [preload]; the first
 * read waits for it, so nothing reads before the first frame on the main thread.
 */
object Prefs {
    private fun of(context: Context): SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun preload(context: Context) {
        of(context)
    }

    fun hidden(context: Context) = of(context).getBoolean("hidden", false)

    fun flags(context: Context) = if (hidden(context)) NativeCore.FLAG_SHOW_HIDDEN else 0

    fun setHidden(context: Context, on: Boolean) = of(context).edit().putBoolean("hidden", on).apply()

    fun openInBlitz(context: Context) = of(context).getBoolean("viewers", true)

    fun setOpenInBlitz(context: Context, on: Boolean) =
        of(context).edit().putBoolean("viewers", on).apply()

    /** The text viewer's size in sp, and whether it wraps lines. */
    fun textSize(context: Context, otherwise: Float) = of(context).getFloat("text.size", otherwise)

    fun setTextSize(context: Context, sp: Float) = of(context).edit().putFloat("text.size", sp).apply()

    fun textWrap(context: Context) = of(context).getBoolean("text.wrap", true)

    fun setTextWrap(context: Context, on: Boolean) =
        of(context).edit().putBoolean("text.wrap", on).apply()

    fun showTime(context: Context) = of(context).getBoolean("time", true)

    fun setShowTime(context: Context, on: Boolean) = of(context).edit().putBoolean("time", on).apply()

    fun defaultOrder(context: Context) = order(of(context).getInt("sort", 0))

    fun setDefaultOrder(context: Context, order: Order) =
        of(context).edit().putInt("sort", code(order)).apply()

    /** A category stays newest first, as MediaStore gives it. */
    fun order(context: Context, place: ByteArray): Order {
        if (Category.at(place) != null) return Order.NAME
        val saved = of(context).getInt(key("sort.", place), -1)
        return if (saved < 0) defaultOrder(context) else order(saved)
    }

    fun setOrder(context: Context, place: ByteArray, order: Order) =
        of(context).edit().putInt(key("sort.", place), code(order)).apply()

    fun grid(context: Context, place: ByteArray): Boolean {
        val category = Category.at(place)
        return of(context).getBoolean(
            key("grid.", place), category == Category.IMAGES || category == Category.VIDEOS)
    }

    fun setGrid(context: Context, place: ByteArray, grid: Boolean) =
        of(context).edit().putBoolean(key("grid.", place), grid).apply()

    private fun code(order: Order) = order.by * 2 + if (order.descending) 1 else 0

    private fun order(code: Int) = Order(code / 2, code % 2 == 1)

    /** A path can hold bytes that the settings file can't. */
    private fun key(prefix: String, place: ByteArray) =
        prefix + Base64.getEncoder().encodeToString(place)

    fun theme(context: Context) = of(context).getInt("theme", THEME_SYSTEM)

    /**
     * From Android 12 the system keeps the choice and applies it before the app starts, starting
     * window included, so the first frame costs nothing and is right. Android 11 has no such thing:
     * one byte of our own is read as the activity attaches.
     */
    fun setTheme(activity: Activity, theme: Int) {
        of(activity).edit().putInt("theme", theme).apply()
        if (Build.VERSION.SDK_INT >= 31) {
            activity.getSystemService(UiModeManager::class.java).setApplicationNightMode(
                when (theme) {
                    THEME_LIGHT -> UiModeManager.MODE_NIGHT_NO
                    THEME_DARK -> UiModeManager.MODE_NIGHT_YES
                    else -> UiModeManager.MODE_NIGHT_AUTO
                })
        } else {
            themeFile(activity).writeBytes(byteArrayOf(theme.toByte()))
            activity.recreate()
        }
    }

    /** Android 11 only: the configuration that forces the chosen theme, or null. */
    fun themeOverride(context: Context): Configuration? {
        val file = themeFile(context)
        if (!file.exists()) return null
        val night = when (file.readBytes().firstOrNull()?.toInt()) {
            THEME_LIGHT -> Configuration.UI_MODE_NIGHT_NO
            THEME_DARK -> Configuration.UI_MODE_NIGHT_YES
            else -> return null
        }
        return Configuration().apply {
            // A new Configuration would otherwise reset the user's font size.
            fontScale = 0f
            uiMode = night
        }
    }

    private fun themeFile(context: Context) = File(context.noBackupFilesDir, "theme")
}
