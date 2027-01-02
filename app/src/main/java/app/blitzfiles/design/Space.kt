package app.blitzfiles.design

/**
 * The spacing every screen uses, in dp. Sheets have their own edge, [Frame.SIDE]. Nothing here
 * needs Android.
 */
object Space {
    /** From the side of the screen to titles, paths, rows, tiles, chips, the dock and messages. */
    const val EDGE = 16
    const val TIGHT = 4
    const val SMALL = 8
    const val MID = 12
    // Spacing is measured between what is seen. A touch target may reach into the gap around it,
    // and never makes one.
    /** From a heading's or a label's ink to what it heads. */
    const val HEAD = 10
    /** From content to the next heading's ink. */
    const val SECTION = 20
    /** From a title's baseline to the capitals of the line under it. */
    const val TITLE_LINE = 14
    /** A list row's picture or mark, and what keeps it from the words. */
    const val PICTURE = 40
    const val PICTURE_GAP = 14
    /** The least a finger can hit. */
    const val TOUCH = 48
    /** An icon in a button as wide as [TOUCH] stands this far in from the button's edge. */
    const val ICON_INSET = (TOUCH - Style.ICON) / 2
    /** Where a button goes so that its icon is at [EDGE]. */
    const val BUTTON_EDGE = EDGE - ICON_INSET
    /** The title's row, and the line of path and count under it. Every screen has both. */
    const val TITLE = 60
    /** A list row. */
    const val ROW = 64
    /** The field's height. */
    const val FIELD = 52
    /** Lists, sheets, messages and the dock grow no wider than this. */
    const val WIDEST = 700

    /** A window less high than this has its title, path and count on one line. */
    const val SHORT = 480

    /** How high the dock is made for what is in it: not at all for nothing, else as it asks. */
    fun dockRow(nothing: Boolean, asks: Int) = if (nothing) 0 else asks

    /** What a window [width] dp wide leaves at each side of something that stops growing. */
    fun side(width: Int) = maxOf(0, (width - WIDEST + 1) / 2)
}
