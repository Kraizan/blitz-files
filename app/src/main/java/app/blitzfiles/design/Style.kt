package app.blitzfiles.design

import android.graphics.Typeface

/**
 * Sizes and faces. With [Space], [Radius], [Motion] and the two colors.xml files, this is the
 * whole look: a later change of look is made in these.
 */
object Style {
    /** An icon's side, and a small one's, dp. */
    const val ICON = 24
    const val ICON_SMALL = 20
    /** The line between two rows and round a floating bar, dp. */
    const val LINE = 1
    /** The thread that joins the rows of a folder, and the mark under what a search found, dp. */
    const val WIRE = 2
    /** How strongly what can't be used now is drawn. */
    const val DIMMED = 0.4f
    /** The handle that drags through a long list, page or text, dp. */
    const val THUMB_WIDE = 6
    const val THUMB_INSET = 4
    /** The switch, and its knob, dp. */
    const val SWITCH_WIDE = 46
    const val SWITCH_HIGH = 28
    const val SWITCH_KNOB = 22

    // Text sizes, sp.
    /** Home's free space, and the percent of a copy. */
    const val HERO = 52f
    /** The one large figure of a sheet. */
    const val FIGURE = 44f
    /** The extension drawn large over a file's preview. */
    const val PREVIEW_MARK = 48f
    const val SCREEN_TITLE = 30f
    const val WORDMARK = 24f
    const val EMPTY_TITLE = 22f
    const val TITLE = 20f
    const val SECTION = 18f
    const val BODY = 16f
    const val MARK = 15f
    const val SECONDARY = 14f
    const val DETAIL = 13f
    const val SMALL = 12f
    const val TINY = 11f

    // Line heights, sp. [TextStyle] says which words take which.
    const val FIGURE_LINE = 52f
    const val TITLE_LINE = 28f
    const val ENTRY_LINE = 24f
    const val BODY_LINE = 22f
    const val MARK_LINE = 21f
    const val VALUE_LINE = 20f
    const val DETAIL_LINE = 18f
    const val SMALL_LINE = 16f

    // One family, the system's; weight carries the hierarchy.
    val REGULAR: Typeface get() = Typeface.DEFAULT
    val MEDIUM: Typeface get() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val SEMIBOLD: Typeface get() = Typeface.create(Typeface.DEFAULT, 600, false)
    val BOLD: Typeface get() = Typeface.DEFAULT_BOLD
    val MONO: Typeface get() = Typeface.MONOSPACE
}
