package app.blitzfiles.external

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.FileProvider
import app.blitzfiles.R
import app.blitzfiles.core.Listing
import app.blitzfiles.core.textOf
import app.blitzfiles.design.Look
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import app.blitzfiles.design.textButton
import app.blitzfiles.ops.Picked
import java.io.File

/** Choosing files for another app: which can be chosen, and handing them back. */
class ChooseMode(private val types: List<String>, val multiple: Boolean) {
    /** Set once the screen is made. */
    lateinit var activity: Activity
    lateinit var say: (CharSequence) -> Unit
    /** Ticks a file that is on a card at home, where nothing can be ticked. */
    lateinit var tick: (ByteArray) -> Unit
    private var chosen: () -> List<Picked> = { emptyList() }
    private var bar: View? = null

    val title get() = activity.getString(
        if (multiple) R.string.choose_files else R.string.choose_file)

    private fun name(path: ByteArray) = String(path, Charsets.UTF_8).substringAfterLast('/')

    fun fits(path: ByteArray) = accepts(types, Incoming.typeOf(name(path)))

    /** A file inside a ZIP has no file of its own to hand over. */
    fun fits(listing: Listing, i: Int) = listing.archive == null && fits(listing.path(i))

    fun refuse(listing: Listing? = null) = say(activity.getString(
        if (listing?.archive != null) R.string.choose_extract_first else R.string.choose_wrong_type))

    /** A tap on a file outside a list. */
    fun offered(path: ByteArray) {
        if (!fits(path)) refuse()
        else if (multiple) tick(path)
        else give(listOf(path))
    }

    /** The dock while files are ticked. */
    fun bar(selected: () -> List<Picked>): View {
        chosen = selected
        return bar ?: LinearLayout(activity).also { row ->
            val side = activity.dp(Space.EDGE)
            row.setPadding(side, 0, side, 0)
            row.addView(activity.textButton(activity.getString(R.string.choose_done), Look.FILLED) {
                give(chosen().map { it.path })
            }, LinearLayout.LayoutParams(-1, -2))
            bar = row
        }
    }

    /** Hands [paths] back, readable and nothing more, and leaves. */
    fun give(paths: List<ByteArray>) {
        if (paths.isEmpty()) return
        if (paths.size > MOST_ITEMS) return say(activity.getString(R.string.too_many, MOST_ITEMS))
        val uris = ArrayList<Uri>(paths.size)
        for (path in paths) uris.add(uriOf(path) ?: return say(
            activity.getString(R.string.cannot_open_file)))
        val result = Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!multiple) result.data = uris[0]
        result.clipData = ClipData.newRawUri(null, uris[0]).apply {
            for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
        }
        activity.setResult(Activity.RESULT_OK, result)
        activity.finish()
    }

    private fun uriOf(path: ByteArray): Uri? {
        val text = textOf(path) ?: return null
        return try {
            val file = File(text)
            // Never the app's own, also through a link.
            if (!isShared(file.canonicalPath, activity.packageName)) return null
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        } catch (e: Exception) {
            null
        }
    }
}
