package app.blitzfiles.core

import app.blitzfiles.R

/** Where a file came from, as worked out from the folders on its path. */
enum class Origin { WHATSAPP, CAMERA, DOWNLOADS, SCREENSHOTS, STORAGE, FOLDER }

/** The origin of the file at [path], and its path in storage for [Origin.FOLDER]. */
fun origin(path: String, root: String): Pair<Origin, String> {
    val folder = path.substringBeforeLast('/', "")
    val inside = folder.removePrefix(root).trim('/')
    val parts = inside.split('/')
    return when {
        inside.isEmpty() -> Origin.STORAGE to ""
        parts.any { it.startsWith(StorageFolders.WHATSAPP_NAME) || it == StorageFolders.WHATSAPP_PACKAGE } -> Origin.WHATSAPP to ""
        parts.any { it == StorageFolders.SCREENSHOTS_NAME } -> Origin.SCREENSHOTS to ""
        inside == StorageFolders.CAMERA ||
            inside.startsWith(StorageFolders.CAMERA + "/") -> Origin.CAMERA to ""
        inside == StorageFolders.DOWNLOAD -> Origin.DOWNLOADS to ""
        else -> Origin.FOLDER to inside
    }
}

fun android.content.Context.originName(path: String, root: String): String {
    val volume = Volumes.of(path)
    val (origin, folder) = origin(path, volume?.path ?: root)
    return when (origin) {
        Origin.WHATSAPP -> getString(R.string.whatsapp)
        Origin.CAMERA -> getString(R.string.camera)
        Origin.DOWNLOADS -> getString(R.string.downloads)
        Origin.SCREENSHOTS -> getString(R.string.screenshots)
        Origin.STORAGE -> volume?.label ?: getString(R.string.internal_storage)
        Origin.FOLDER -> folder
    }
}
