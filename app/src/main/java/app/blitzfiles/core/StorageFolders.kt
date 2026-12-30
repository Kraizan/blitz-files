package app.blitzfiles.core

/** The folders Android and other apps keep files in, by their names under the storage root. */
object StorageFolders {
    const val DOWNLOAD = "Download"
    const val CAMERA = "DCIM/Camera"
    const val SCREENSHOTS_NAME = "Screenshots"
    const val CAMERA_SCREENSHOTS = "DCIM/$SCREENSHOTS_NAME"
    const val PICTURE_SCREENSHOTS = "Pictures/$SCREENSHOTS_NAME"
    /** What WhatsApp's folders are called and begin with, and its package's name. */
    const val WHATSAPP_NAME = "WhatsApp"
    const val WHATSAPP_PACKAGE = "com.whatsapp"
    val WHATSAPP_MEDIA = listOf("Android/media/$WHATSAPP_PACKAGE/$WHATSAPP_NAME/Media",
        "$WHATSAPP_NAME/Media",
        "Android/media/$WHATSAPP_PACKAGE.w4b/$WHATSAPP_NAME Business/Media")
    /** Where MediaStore keeps the previews it has made. */
    const val MOVIE_PREVIEWS = "Movies/.thumbnails"
    const val PICTURE_PREVIEWS = "Pictures/.thumbnails"
}
