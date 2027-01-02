package app.blitzfiles.design

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.Px
import app.blitzfiles.R

/** How round each kind of surface is, dp. A corner is never rounder than half its side. */
object Radius {
    /** A legend's square of colour. */
    const val DOT = 2
    /** A grouped card, home's storage card and a chip card. */
    const val CARD = 16
    /** A thumbnail, and a grid's picture or tile. */
    const val TILE = 12
    /** The tile of a file's mark in a row. */
    const val MARK = 10
    /** A message, and the floating bar of actions. */
    const val BAR = 20
    /** A sheet's top corners. */
    const val SHEET = 24
    /** Fields, chips and buttons: pills, whatever their height. */
    const val PILL = 100
}

/** A rounded fill, [stroke]d with a line if given. */
fun Context.rounded(
    @ColorRes fill: Int, radius: Int = Radius.CARD, @ColorRes stroke: Int = 0,
): GradientDrawable = roundedColor(getColor(fill), radius).apply {
    if (stroke != 0) setStroke(maxOf(1, dp(Style.LINE)), getColor(stroke))
}

fun Context.roundedColor(@ColorInt color: Int, radius: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

/** [rounded] held in from the edges, in pixels: what is seen is smaller than what is pressed. */
fun Context.insetRounded(
    @ColorRes fill: Int, radius: Int, @Px insetX: Int, @Px insetY: Int, @ColorRes stroke: Int = 0,
): Drawable = InsetDrawable(rounded(fill, radius, stroke), insetX, insetY, insetX, insetY)

/** Rounded at the top only, as a sheet is. */
fun Context.topRounded(@ColorRes fill: Int, radius: Int) = roundedColor(getColor(fill), 0).apply {
    val round = dp(radius).toFloat()
    cornerRadii = floatArrayOf(round, round, round, round, 0f, 0f, 0f, 0f)
}

/** The tint of a press on a rounded surface. */
fun Context.pressRounded(radius: Int = Radius.CARD, @Px insetX: Int = 0, @Px insetY: Int = 0) =
    whilePressed(InsetDrawable(roundedColor(getColor(R.color.press), radius),
        insetX, insetY, insetX, insetY))

/** A rounded surface that is pressed: a card, a button. */
fun View.surface(
    @ColorRes fill: Int = R.color.surface, radius: Int = Radius.CARD, @ColorRes stroke: Int = 0,
) {
    background = context.rounded(fill, radius, stroke)
    foreground = context.pressRounded(radius)
}
