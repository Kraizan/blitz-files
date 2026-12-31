package app.blitzfiles.external

/**
 * What the screen is being used for when another app asked for it. All of it stays empty in
 * Blitz's own process: requests from other apps run in a process of their own.
 */
object Modes {
    /** A request from another app is on screen: nothing may delete, move or change settings. */
    var active = false
    /** Set while another app waits for a file to be chosen. */
    var choose: ChooseMode? = null
    /** Told when the viewer has closed. */
    var viewerClosed: (() -> Unit)? = null
    /** Keeps the copy on show in a folder. */
    var saveCopy: ((ByteArray) -> Unit)? = null
}
