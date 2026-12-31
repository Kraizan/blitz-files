package app.blitzfiles.design

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.widget.TextView
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.home.Face

/**
 * The stylesheet: how each kind of words looks. Words of one kind are styled from here and
 * nowhere else. [line] is the height of a line, sp, for text set by [sheetText]. [color] is the
 * usual one; a caller whose ground differs gives its own.
 *
 * [Face.DISPLAY] is put on by [title], which knows the letters it has to cover.
 */
enum class TextStyle(
    val sp: Float,
    val face: Face,
    @param:ColorRes @get:ColorRes val color: Int = R.color.ink,
    val line: Float = 0f,
) {
    // Headers, one style for each level.
    /** A screen's title. */
    SCREEN_TITLE(Style.SCREEN_TITLE, Face.DISPLAY),
    /** The title of a sheet or dialog. */
    SHEET_TITLE(Style.TITLE, Face.DISPLAY, line = Style.TITLE_LINE),
    /** The headline of an empty place. */
    EMPTY_TITLE(Style.EMPTY_TITLE, Face.DISPLAY),
    /** The name of a file under or over a large picture of it: details, the player. */
    SUBJECT_LARGE(Style.TITLE, Face.BOLD, line = Style.TITLE_LINE),
    /** The name of what a sheet is about, beside its mark, and a figure or fact. */
    SUBJECT(Style.BODY, Face.BOLD, line = Style.BODY_LINE),
    /** The headings of home. */
    HOME_HEADING(Style.MARK, Face.BOLD),
    /** A section's heading in a list, a sheet or a page. */
    GROUP(Style.DETAIL, Face.BOLD, R.color.ink_soft, Style.DETAIL_LINE),

    // The rest.
    /** A list row's name. */
    ITEM(Style.BODY, Face.MEDIUM),
    /** A line of a menu or of settings, and what is typed. */
    ENTRY(Style.BODY, Face.REGULAR, line = Style.ENTRY_LINE),
    /** What a screen says of itself: empty, loading, asking. */
    BODY_SOFT(Style.BODY, Face.REGULAR, R.color.ink_soft),
    /** What a dialog says. */
    SAY(Style.MARK, Face.REGULAR, line = Style.MARK_LINE),
    /** A button of a sheet or dialog, and the one beside a name field. */
    SHEET_BUTTON(Style.MARK, Face.BOLD),
    /** Every other button, and a chip. */
    BUTTON(Style.SECONDARY, Face.BOLD),
    /** A short name in a small place: the path, the mini player, the video's times. */
    NAME_SMALL(Style.SECONDARY, Face.MEDIUM),
    /** A value under a label, smaller than a fact. */
    VALUE_SMALL(Style.SECONDARY, Face.BOLD, line = Style.VALUE_LINE),
    /** A second line. */
    DETAIL(Style.DETAIL, Face.REGULAR, R.color.ink_soft, Style.DETAIL_LINE),
    /** A second line that has to be read over a fill: messages. */
    DETAIL_STRONG(Style.DETAIL, Face.MEDIUM, line = Style.DETAIL_LINE),
    /** Why something can't be done. */
    ERROR(Style.DETAIL, Face.BOLD, R.color.danger),
    /** A label over a value, and counts and times. */
    LABEL(Style.SMALL, Face.REGULAR, R.color.ink_soft, Style.SMALL_LINE),
    /** The name under an action's icon. */
    ACTION(Style.SMALL, Face.BOLD),
    /** The name on a tile with a cut corner. */
    CHIP_SMALL(Style.SMALL, Face.MEDIUM),
    /** The one large figure of a sheet. */
    FIGURE(Style.FIGURE, Face.DISPLAY, line = Style.FIGURE_LINE),
}

private val Face.typeface: Typeface get() = when (this) {
    Face.BOLD -> Style.BOLD
    Face.MEDIUM -> Style.MEDIUM
    // The bold stands in until [title] has the display face.
    Face.DISPLAY -> Style.BOLD
    Face.REGULAR -> Style.REGULAR
}

/** Sets size, face and colour. A title then takes its words through [title]. */
fun TextView.style(style: TextStyle, @ColorRes color: Int = style.color) {
    textSize = style.sp
    if (style.face != Face.DISPLAY) typeface = style.face.typeface
    setTextColor(context.getColor(color))
}

/** A style for words that are drawn on a canvas. */
fun Context.textPaint(style: TextStyle, @ColorRes color: Int = style.color) =
    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = spPx(style.sp)
        typeface = style.face.typeface
        this.color = getColor(color)
    }

/** What a screen says of itself where its list would be: soft, centred, evenly broken. */
fun TextView.statusStyle() {
    style(TextStyle.BODY_SOFT)
    gravity = android.view.Gravity.CENTER_HORIZONTAL
    breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
}
