package app.blitzfiles.documents

/** How much of one PDF is read. A file past any of them is cut short or skipped. */
internal object DocumentLimits {
    const val PAGES = 50
    const val CHARS = 512 * 1024
    const val FILE_BYTES = 200L * 1024 * 1024
    /** For the whole file, and for any one call to the reader, which it is ended for passing. */
    const val FILE_MS = 20_000L
    const val CALL_MS = 8_000L
    /** Documents asked for, and written, at once: being killed loses no more than these. */
    const val BATCH = 8
    /** The same for titles alone, which are quick to read again. */
    const val TITLE_BATCH = 32
    /** The lines of a first page that are measured for its title, and the longest it may take. */
    const val TITLE_LINES = 60
    const val TITLE_MS = 500L
    /** How long the reader's process and a half-read file are kept after reading is left. */
    const val KEEP_MS = 30_000L

    /** Quiet time after a touch or a key before reading starts. */
    const val QUIET_MS = 3_000L
    /** How long the app reads before it rests, and how long it rests. */
    const val SLICE_MS = 4_000L
    const val REST_MS = 1_000L
    /** Under this share of charge, in percent, and not charging, nothing is read. */
    const val LOW_BATTERY = 15
}
