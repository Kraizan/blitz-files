package app.blitzfiles.home

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import app.blitzfiles.R
import app.blitzfiles.design.Fonts
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.spPx

/**
 * The app's name over home, small. The view is as high as its letters are, so that the space
 * around it is the space that is seen.
 */
@SuppressLint("ViewConstructor")
class Wordmark(context: Context) : View(context) {
    private val name = context.getString(R.string.app_name)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.ink)
        typeface = Fonts.face(context, name)
    }
    private val ink = Rect()

    init {
        contentDescription = name
        isAccessibilityHeading = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Read again each time: the text size may have been changed.
        paint.textSize = context.spPx(Style.WORDMARK)
        paint.getTextBounds(name, 0, name.length, ink)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ink.height())
    }

    override fun onDraw(canvas: Canvas) {
        val edge = context.dp(Space.EDGE)
        val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - edge - ink.right
            else edge - ink.left
        canvas.drawText(name, x.toFloat(), -ink.top.toFloat(), paint)
    }
}
