package app.blitzfiles.ops

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.blitzfiles.R
import app.blitzfiles.core.extensionOf
import java.io.File

/** For what has no type, or several that share nothing. */
private const val ANY_TYPE = "*/*"

/** Hands a file to another app with read access only. */
class FileActions(
    private val activity: Activity,
    private val say: (CharSequence) -> Unit,
) {
    /** Takes what Blitz shows itself; false for the rest. */
    var inBlitz: (ByteArray) -> Boolean = { false }

    fun open(path: ByteArray) {
        if (!inBlitz(path)) send(path, ::view)
    }

    /** Another app, asked for each time. */
    fun openWith(path: ByteArray) = send(path) { uri, type ->
        Intent.createChooser(view(uri, type), activity.getString(R.string.open_with))
    }

    private fun view(uri: Uri, type: String) =
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun share(paths: List<ByteArray>) {
        val uris = ArrayList<Uri>(paths.size)
        val types = HashSet<String>()
        for (path in paths) {
            val (uri, type) = handle(path) ?: return
            uris.add(uri)
            types.add(type)
        }
        if (uris.isEmpty()) return
        // One type if they all have it, else one kind, else anything.
        val kinds = types.mapTo(HashSet()) { it.substringBefore('/') }
        val type = types.singleOrNull() ?: kinds.singleOrNull()?.let { "$it/*" } ?: ANY_TYPE
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uris[0]).apply {
            for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
        }
        start(Intent.createChooser(send, activity.getString(R.string.share)))
    }

    /** The read-only handle and type to give another app, or null after saying why not. */
    private fun handle(path: ByteArray): Pair<Uri, String>? {
        val text = String(path, Charsets.UTF_8)
        // FileProvider takes a String, so a name that isn't valid UTF-8 can't be handed over.
        if (!text.toByteArray(Charsets.UTF_8).contentEquals(path)) {
            toast(R.string.bad_name)
            return null
        }
        val type = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extensionOf(text.substringAfterLast('/'))) ?: ANY_TYPE
        return try {
            FileProvider.getUriForFile(
                activity, "${activity.packageName}.fileprovider", File(text)) to type
        } catch (e: IllegalArgumentException) {
            // Outside shared storage, for example through a symlink.
            toast(R.string.cannot_open_file)
            null
        }
    }

    private fun send(path: ByteArray, intent: (Uri, String) -> Intent) {
        val (uri, type) = handle(path) ?: return
        start(intent(uri, type))
    }

    private fun start(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast(R.string.no_app)
        } catch (e: SecurityException) {
            toast(R.string.cannot_open_file)
        }
    }

    private fun toast(message: Int) = say(activity.getString(message))
}
