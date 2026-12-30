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

    const val OK = 0
    const val NEEDS_PASSWORD = 1
    const val UNSUPPORTED = 2
    const val DAMAGED = 3
    const val FAILED = 4

    const val BYTES_PER_PIXEL = 4
    /** The most pages and the longest page side that are believed. */
    const val MOST_PAGES = 100_000
    const val MOST_POINTS = 20_000
    /** Sizes asked for at once. */
    const val SIZE_BATCH = 16
}
