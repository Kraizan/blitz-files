package app.blitzfiles.design

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.widget.TextView
import androidx.annotation.ColorRes
import app.blitzfiles.R

/** A weight of the one family. */
enum class Face {
    REGULAR, MEDIUM, SEMIBOLD, BOLD;

    val typeface: Typeface
        get() = when (this) {
            REGULAR -> Style.REGULAR
            MEDIUM -> Style.MEDIUM
            SEMIBOLD -> Style.SEMIBOLD
            BOLD -> Style.BOLD
        }
}

/**
 * The stylesheet: how each kind of words looks. Words of one kind are styled from here and
 * nowhere else. [line] is the height of a line, sp, for text set by [sheetText]. [color] is the
 * usual one; a caller whose ground differs gives its own.
 */
enum class TextStyle(
    val sp: Float,
    val face: Face,
    @param:ColorRes @get:ColorRes val color: Int = R.color.ink,
    val line: Float = 0f,
) {
    // Headers, one style for each level.
    /** A screen's title. */
    SCREEN_TITLE(Style.SCREEN_TITLE, Face.BOLD),
    /** The app's name over home. */
    WORDMARK(Style.WORDMARK, Face.BOLD),
    /** The title of a sheet or dialog. */
    SHEET_TITLE(Style.TITLE, Face.SEMIBOLD, line = Style.TITLE_LINE),
    /** The headline of an empty place. */
    EMPTY_TITLE(Style.EMPTY_TITLE, Face.SEMIBOLD),
    /** The name of a file under or over a large picture of it: details, the player. */
    SUBJECT_LARGE(Style.TITLE, Face.SEMIBOLD, line = Style.TITLE_LINE),
    /** The name of what a sheet is about, beside its mark, and a figure or fact. */
    SUBJECT(Style.BODY, Face.SEMIBOLD, line = Style.BODY_LINE),
    /** A section's heading on a page of sections, as on home. */
    SECTION(Style.SECTION, Face.SEMIBOLD),
    /** A section's heading in a list, a sheet or a page. */
    GROUP(Style.DETAIL, Face.SEMIBOLD, R.color.ink_soft, Style.DETAIL_LINE),

    // The rest.
    /** A list row's name. */
    ITEM(Style.BODY, Face.REGULAR),
    /** A line of a menu or of settings, and what is typed. */
    ENTRY(Style.BODY, Face.REGULAR, line = Style.ENTRY_LINE),
    /** What a screen says of itself: empty, loading, asking. */
    BODY_SOFT(Style.BODY, Face.REGULAR, R.color.ink_soft),
    /** What a dialog says. */
    SAY(Style.MARK, Face.REGULAR, line = Style.MARK_LINE),
    /** A button of a sheet or dialog, and the one beside a name field. */
    SHEET_BUTTON(Style.BODY, Face.SEMIBOLD),
    /** Every other button, and a chip. */
    BUTTON(Style.SECONDARY, Face.SEMIBOLD),
    /** A short name in a small place: the path, the mini player, the video's times. */
    NAME_SMALL(Style.SECONDARY, Face.MEDIUM),
    /** A value under a label, smaller than a fact. */
    VALUE_SMALL(Style.SECONDARY, Face.SEMIBOLD, line = Style.VALUE_LINE),
    /** A second line. */
    DETAIL(Style.DETAIL, Face.REGULAR, R.color.ink_soft, Style.DETAIL_LINE),
    /** A second line that has to be read over a fill: messages. */
    DETAIL_STRONG(Style.DETAIL, Face.MEDIUM, line = Style.DETAIL_LINE),
    /** Why something can't be done. */
    ERROR(Style.DETAIL, Face.SEMIBOLD, R.color.danger),
    /** A label over a value, and counts and times. */
    LABEL(Style.SMALL, Face.REGULAR, R.color.ink_soft, Style.SMALL_LINE),
    /** The name under an action's icon. */
    ACTION(Style.SMALL, Face.MEDIUM),
    /** The one large figure of a sheet. */
    FIGURE(Style.FIGURE, Face.BOLD, line = Style.FIGURE_LINE),
    /** The figure a whole screen is about. */
    HERO(Style.HERO, Face.BOLD),
}

/** Sets size, face and colour. */
fun TextView.style(style: TextStyle, @ColorRes color: Int = style.color) {
    textSize = style.sp
    typeface = style.face.typeface
    setTextColor(context.getColor(color))
}

/** A style for words that are drawn on a canvas. */
fun Context.textPaint(style: TextStyle, @ColorRes color: Int = style.color) =
    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = spPx(style.sp)
        typeface = style.face.typeface
        this.color = getColor(color)
        fontFeatureSettings = "tnum"
    }

/** What a screen says of itself where its list would be: soft, centred, evenly broken. */
fun TextView.statusStyle() {
    style(TextStyle.BODY_SOFT)
    gravity = android.view.Gravity.CENTER_HORIZONTAL
    breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
}
