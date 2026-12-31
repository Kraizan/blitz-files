package app.blitzfiles.browse

/** The folders that Android 11 and later keep from every file manager, below a storage's top. */
private val BLOCKED = listOf("Android/data", "Android/obb")

/** Whether [dir] is one of those, or inside one, on the storage whose top is [root]. */
fun blockedByAndroid(dir: ByteArray, root: ByteArray): Boolean {
    // Storage ignores case here; the names are plain letters.
    val path = String(dir, Charsets.UTF_8)
    val top = String(root, Charsets.UTF_8)
    return BLOCKED.any {
        val blocked = "$top/$it"
        path.startsWith(blocked, ignoreCase = true) &&
            (path.length == blocked.length || path[blocked.length] == '/')
    }
}
