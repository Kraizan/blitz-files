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
    const val TILE = 40
    const val TILE_GAP = 12
    const val AFTER_HEAD = 4
    const val ROW = 52
    const val ICON_GAP = 20

    /** Segments and buttons. */
    const val PART = 48
    /** One of a stack of them, at large text. */
    const val PART_STACKED = 64
    const val STACK_GAP = 8

    const val LABEL_ABOVE = 12
    const val TEXT_ABOVE = 8
    /** From the ink of a sheet's text to its buttons. */
    const val TEXT_TO_BUTTONS = 18
    /** From the last baseline of a sheet without buttons to its foot, as a menu has it. */
    const val END = 36

    const val PREVIEW = 140
    const val SPLIT = 28

    // The dock, whose field a message lines up with.
    const val DOCK_START = Space.EDGE
    const val DOCK_END = Space.BUTTON_EDGE
    const val DOCK_BUTTON = 48
    const val FIELD_GAP = 4
    const val FIELD_HIGH = Space.FIELD

    const val MESSAGE = 56
}
