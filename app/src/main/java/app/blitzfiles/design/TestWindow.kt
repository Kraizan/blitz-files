package app.blitzfiles.design

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Insets
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import app.blitzfiles.R

/**
 * In a test build only: `--es window "320x568"` and `--ef text 2.0` lay the app out in a window
 * of that many dp, at that text size, in the middle of a plain screen, with the resources that go
 * with it. The phone's own settings are left alone. A window larger than the screen is drawn
 * smaller, with the same number of dp.
 */
object TestWindow {
    /** The window's size in dp while it is not the phone's. */
    private var size: Pair<Int, Int>? = null

    val active get() = size != null

    /** Before any view is made. */
    @Suppress("DEPRECATION")
    fun apply(activity: Activity) {
        val intent = activity.intent
        size = intent.getStringExtra("window")?.split('x')?.mapNotNull { it.toIntOrNull() }
            ?.takeIf { it.size == 2 && it.all { side -> side >= 100 } }?.let { it[0] to it[1] }
        val text = intent.getFloatExtra("text", 0f)
        if (size == null && text <= 0f) return
        val resources = activity.resources
        val config = Configuration(resources.configuration)
        val metrics = resources.displayMetrics
        if (text > 0f) config.fontScale = text
        size?.let { (width, height) ->
            val real = android.content.res.Resources.getSystem().displayMetrics
            val density = minOf(real.density, real.widthPixels / width.toFloat(),
                real.heightPixels / height.toFloat())
            config.densityDpi = (density * android.util.DisplayMetrics.DENSITY_DEFAULT).toInt()
            config.screenWidthDp = width
            config.screenHeightDp = height
            config.smallestScreenWidthDp = minOf(width, height)
            config.orientation = if (width > height) Configuration.ORIENTATION_LANDSCAPE
                else Configuration.ORIENTATION_PORTRAIT
        }
        resources.updateConfiguration(config, metrics)
    }

    /** [view] as the whole screen, or inside the window asked for. */
    fun wrap(activity: Activity, view: View): View {
        val (width, height) = size ?: return view
        val wide = activity.dp(width)
        val tall = activity.dp(height)
        val window = FrameLayout(activity).apply {
            setBackgroundColor(activity.getColor(R.color.background))
            addView(view, FrameLayout.LayoutParams(-1, -1))
        }
        return FrameLayout(activity).apply {
            setBackgroundColor(0xFF777777.toInt())
            addView(window, FrameLayout.LayoutParams(wide, tall, Gravity.CENTER))
            // The phone's bars are outside the window; a keyboard covers what it reaches.
            setOnApplyWindowInsetsListener { outer, insets ->
                val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
                val below = maxOf(0, (outer.height - tall) / 2)
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(),
                        Insets.of(0, 0, 0, maxOf(0, keyboard - below)))
                    .build()
            }
        }
    }
}
