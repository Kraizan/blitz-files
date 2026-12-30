package app.blitzfiles.view

import app.blitzfiles.view.text.isText
import android.view.View
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.extensionOf
import app.blitzfiles.core.iconFor

/** How a file is shown inside Blitz. */
enum class ViewKind {
    /** Photos and videos page together. */
    PHOTO, VIDEO,
    /** Alone in the frame. */
    PDF, TEXT,
    /** No frame: a player over the list. */
    AUDIO;

    val pages get() = this == PHOTO || this == VIDEO
}

private val PHOTOS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp")

/** The one place that says what opens where. Null if Blitz has no way to show it. */
fun viewKind(name: String): ViewKind? {
    val extension = extensionOf(name)
    return when {
        extension in PHOTOS -> ViewKind.PHOTO
        isText(name) -> ViewKind.TEXT
        iconFor(name) == ICON_VIDEO -> ViewKind.VIDEO
        iconFor(name) == ICON_PDF -> ViewKind.PDF
        iconFor(name) == ICON_AUDIO -> ViewKind.AUDIO
        else -> null
    }
}

/** What a content view tells the frame. Main thread. */
interface ContentEvents {
    /** One tap: the bars come or go. */
    fun tapped()
    /** The second line under the name. */
    fun info(line: CharSequence)
    /** [reason] says why, if there is more to say than that it can't be shown. */
    fun failed(reason: CharSequence? = null)
}

/**
 * What the frame holds that isn't a photo: a video over its picture, or a PDF or a text that
 * fills the frame and scrolls and zooms by itself.
 */
interface Content {
    val view: View
    fun show(path: ByteArray, events: ContentEvents)
    /** What the bars cover at the top and the bottom, pixels. */
    fun insets(top: Int, bottom: Int) {}
    /** Follows the app's theme, and the bars with it; otherwise the frame is dark. */
    val themed: Boolean get() = false
    /** Whether lines wrap, or null where there is no such choice. */
    var wrap: Boolean?
        get() = null
        set(_) {}
    /** Gone for good, or out of sight: stops and frees everything. */
    fun release()
}
