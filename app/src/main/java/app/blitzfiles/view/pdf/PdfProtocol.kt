package app.blitzfiles.view.pdf

import android.os.IBinder

/**
 * What the app and [PdfService] say to each other. Every request starts with the interface name
 * and the time limit in ms, after which the service ends its own process. Every reply starts with
 * a status.
 */
internal object PdfProtocol {
    const val NAME = "app.blitzfiles.view.pdf"

    /** In: a file descriptor, the password or null. Out: the page count. */
    const val OPEN = IBinder.FIRST_CALL_TRANSACTION
    /** In: first page, how many. Out: how many, then width and height in points of each. */
    const val SIZES = IBinder.FIRST_CALL_TRANSACTION + 1
    /** In: page, width, height, scale, left, top, shared memory to put ARGB pixels in. */
    const val RENDER = IBinder.FIRST_CALL_TRANSACTION + 2
    /** To read text only. In: a file descriptor. Out: the page count. */
    const val OPEN_TEXT = IBinder.FIRST_CALL_TRANSACTION + 3
    /** In: page, the most characters. Out: the page's text. */
    const val TEXT = IBinder.FIRST_CALL_TRANSACTION + 4
    /** Of the file [OPEN_TEXT] opened. Out: the title on its first page, or "". */
    const val TITLE = IBinder.FIRST_CALL_TRANSACTION + 5

    const val OK = 0
    const val NEEDS_PASSWORD = 1
    const val UNSUPPORTED = 2
    const val DAMAGED = 3
    const val FAILED = 4
    /** Reading has taken more memory than a file may. */
    const val TOO_BIG = 5

    const val BYTES_PER_PIXEL = 4
    /** The most pages and the longest page side that are believed. */
    const val MOST_PAGES = 100_000
    const val MOST_POINTS = 20_000
    /** Sizes asked for at once. */
    const val SIZE_BATCH = 16
    /** The most text sent for one page, so that it fits in a transaction. */
    const val MOST_PAGE_CHARS = 64 * 1024
}
