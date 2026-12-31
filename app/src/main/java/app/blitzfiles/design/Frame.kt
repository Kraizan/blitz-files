package app.blitzfiles.design

/**
 * The one frame every sheet sits in, and the measures of what goes in it and in messages:
 * all in dp. Nothing here needs Android, so that it can be tested.
 */
object Frame {
    const val SIDE = 20
    /** Where content starts, below the handle. */
    const val TOP = 28
    /** Under the content, above the system bar. */
    const val BOTTOM = 16
    const val HANDLE_WIDE = 36
    const val HANDLE_HIGH = 4
    const val HANDLE_AT = 8
    /** The least left above a sheet, below the status bar. */
    const val CLEARANCE = 24

    const val HEAD = 52
    const val TILE = 36
    const val TILE_GAP = 8
    const val AFTER_HEAD = 4
    const val ROW = 52
    const val ICON_GAP = 20

    /** Segments and buttons. */
    const val PART = 48
    /** One of a stack of them, at large text. */
    const val PART_STACKED = 64
    const val PART_GAP = 4
    const val STACK_GAP = 8

    const val LABEL_ABOVE = 12
    const val TEXT_ABOVE = 8
    /** From the ink of a sheet's text to its buttons. */
    const val TEXT_TO_BUTTONS = 18
    /** From the last baseline of a sheet without buttons to its foot, as a menu has it. */
    const val END = 36

    const val PREVIEW = 140
    /** The lean of a picked row's end. */
    const val PICKED_CUT = 15
    const val PREVIEW_CUT = 35
    const val SPLIT = 28

    // The dock, whose field a message lines up with.
    const val DOCK_START = Space.EDGE
    const val DOCK_END = Space.BUTTON_EDGE
    const val DOCK_BUTTON = 48
    const val FIELD_GAP = 4
    const val FIELD_HIGH = 52

    const val MESSAGE = 56

    /** How far a floating bar's left slant reaches in at depth [y] of its [height]. */
    fun leftIn(y: Float, height: Float) = (height - y) * Style.TAN

    /** The same for its right slant, which is parallel to the left. */
    fun rightIn(y: Float) = y * Style.TAN

    /**
     * The end margin of a floating bar's buttons, [buttons] high together, so that the fill of
     * the lowest, [last] high and [inset] down in its box, keeps [gap] from the right slant.
     * The buttons are centred in the [bar], or stand at its foot when [under] the words.
     */
    fun buttonEnd(bar: Int, buttons: Int, last: Int, under: Boolean, inset: Int, gap: Int): Int {
        val top = if (under) bar - buttons else (bar - buttons) / 2
        return rightIn((top + buttons - last + inset).toFloat()).toInt() + gap
    }

    /**
     * Part [at] of [count] equal parts standing side by side, each [width] by [height] pixels in a
     * view of its own: where its top and bottom edges start and end, as {top left, top right,
     * bottom right, bottom left}. The inner edges lean at the lightning's angle, [gap] apart; the outer
     * ones are straight. An edge may reach a little outside its view.
     */
    fun partShape(at: Int, count: Int, width: Float, height: Float, gap: Float): FloatArray {
        val lean = height * Style.TAN / 2
        val first = at == 0
        val last = at == count - 1
        return floatArrayOf(
            if (first) 0f else gap / 2 + lean,
            if (last) width else width - gap / 2 + lean,
            if (last) width else width - gap / 2 - lean,
            if (first) 0f else gap / 2 - lean,
        )
    }
}
