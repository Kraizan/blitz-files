package app.blitzfiles.browse

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space as Gap
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.testBanner
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressSlant
import app.blitzfiles.design.title
import app.blitzfiles.ops.Look
import app.blitzfiles.ops.textButton

/** The drawing at the top: its height and between its blocks, dp. The button's height. */
private const val DRAWING_HIGH = 80
private const val DRAWING_GAP = 3
private const val BUTTON_HIGH = 56

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * The app's name and a picture like home's map at the top, and what is asked at the bottom, under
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
        setTextColor(activity.getColor(R.color.ink))
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        isAccessibilityHeading = true
        title(activity.getString(R.string.app_name))
        // As large as the width takes, whatever the text size.
        setAutoSizeTextTypeUniformWithConfiguration(24, 56, 1, TypedValue.COMPLEX_UNIT_DIP)
    }, LinearLayout.LayoutParams(MATCH, activity.dp(DRAWING_HIGH)))
    column.addView(Strip(activity), LinearLayout.LayoutParams(MATCH,
        activity.dp(if (window.screenHeightDp < 640) 80 else 144)).apply { topMargin = edge })
    column.addView(Gap(activity), LinearLayout.LayoutParams(MATCH, 0, 1f))
    column.addView(TextView(activity).apply {
        setText(R.string.permission_message)
        textSize = Style.BODY
        setTextColor(activity.getColor(R.color.ink_soft))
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
        val cut = activity.dp(Style.FIELD_CUT).toFloat()
        background = Slant(activity.getColor(R.color.strong), cut, cut)
        foreground = activity.pressSlant(cut, cut)
    }, LinearLayout.LayoutParams(MATCH, WRAP))
}

/** A picture in the manner of the storage map: the type colours in two slanted rows. */
@SuppressLint("ViewConstructor")
private class Strip(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val gap = context.dp(DRAWING_GAP).toFloat()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val middle = height * 0.56f
        row(canvas, 0f, middle - gap, intArrayOf(ICON_FILE, ICON_VIDEO), floatArrayOf(0.62f, 0.38f))
        row(canvas, middle, height.toFloat(),
            intArrayOf(ICON_DOCUMENT, ICON_IMAGE, ICON_APK, ICON_AUDIO),
            floatArrayOf(0.34f, 0.3f, 0.2f, 0.16f))
    }

    private fun row(
        canvas: Canvas, top: Float, foot: Float, kinds: IntArray, shares: FloatArray,
    ) {
        // The lightning's 14 degrees.
        val lean = (foot - top) * 0.25f
        var x = 0f
        kinds.forEachIndexed { i, kind ->
            val end = if (i == kinds.lastIndex) width.toFloat() else x + width * shares[i]
            path.rewind()
            path.moveTo(if (i == 0) x else x + lean, top)
            path.lineTo(if (i == kinds.lastIndex) end else end + lean - gap, top)
            path.lineTo(if (i == kinds.lastIndex) end else end - gap, foot)
            path.lineTo(x, foot)
            path.close()
            fill.color = context.getColor(Tone.of(kind).fill)
            canvas.drawPath(path, fill)
            x = end
        }
    }
}
