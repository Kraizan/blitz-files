package app.blitzfiles.design

import android.graphics.Typeface

/**
 * Shapes and type. A new look replaces these, the colours in the colors.xml files, the drawables,
 * the font, and each kind's colours in TypeArt.kt; nothing else says how the app looks.
 */
object Style {
    /** The lightning: a cut this much aside for each step down, 14 degrees from vertical. */
    const val TAN = 0.249f
    /** The corner cut from type buttons and recent cards, dp aside and down. */
    const val CORNER = 9
    const val CORNER_HIGH = 36
    /** A scroll thumb's bar and what keeps it from the edge, and its bubble's cut, dp. */
    const val THUMB_WIDE = 8
    const val THUMB_INSET = 4
    const val BUBBLE_CUT = 12
    /** The end of the search field and of chips, dp aside. */
    const val FIELD_CUT = 13
    const val CHIP_CUT = 9

    /** An icon's side, dp. */
    const val ICON = 24
    /** The fill of a chip is this much less high, dp, at top and bottom than what is pressed. */
    const val CHIP_INSET = 6
    /** A picked row's fill stands this far in from its top and bottom, dp. */
    const val SELECTED_INSET = 1
    /** How strongly what can't be used now is drawn. */
    const val DIMMED = 0.4f
    /** The folder's drawing, in units of its own, with a tab to the left of [FOLDER_TAB]. */
    const val FOLDER_WIDE = 34f
    const val FOLDER_HIGH = 28f
    const val FOLDER_TAB = 14f
    const val FOLDER_TAB_END = 16f
    const val FOLDER_TAB_HIGH = 6f

    // Line heights, sp. [TextStyle] says which words take which.
    const val TITLE_LINE = 28f
    const val ENTRY_LINE = 24f
    const val VALUE_LINE = 20f
    const val FIGURE_LINE = 52f
    const val SMALL_LINE = 16f
    const val DETAIL_LINE = 18f
    const val MARK_LINE = 21f
    const val BODY_LINE = 22f

    // Text sizes, sp.
    const val FIGURE = 44f
    const val EMPTY_TITLE = 22f
    const val TITLE = 20f
    /** The extension drawn large over a file's preview. */
    const val PREVIEW_MARK = 56f
    const val SCREEN_TITLE = 30f
    /** The app's name over home. */
    const val WORDMARK = 17f
    const val TINY = 11f
    const val AREA_MARK = 19f
    const val MARK_HOME = 17f
    const val BODY = 16f
    const val MARK = 15f
    const val SECONDARY = 14f
    const val DETAIL = 13f
    const val SMALL = 12f

    val MEDIUM: Typeface get() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface get() = Typeface.DEFAULT_BOLD
    val REGULAR: Typeface get() = Typeface.DEFAULT
    val MONO: Typeface get() = Typeface.MONOSPACE
    /** Extension marks. */
    val CONDENSED: Typeface get() = Typeface.create("sans-serif-condensed", Typeface.BOLD)
}
