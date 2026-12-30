package app.blitzfiles.volumes

import android.app.Activity
import android.text.format.Formatter
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Volumes
import app.blitzfiles.design.SheetItem

/** One row of a sheet for each card and drive, with its free space. */
fun volumeItems(activity: Activity, open: (ByteArray) -> Unit): List<SheetItem> =
    Volumes.list.map { volume ->
        val free = activity.getString(R.string.volume_free,
            Formatter.formatShortFileSize(activity, volume.free))
        SheetItem(volume.label, detail = free, single = false, icon = R.drawable.ic_storage) {
            open(volume.root)
        }
    }

/** Internal storage and every volume, to choose a destination on. */
fun choosePlace(activity: Activity, views: BrowserViews, internal: ByteArray, open: (ByteArray) -> Unit) {
    fun go(place: ByteArray) {
        views.hideSheet()
        open(place)
    }
    val items = listOf(SheetItem(activity.getString(R.string.internal_storage), single = false,
        icon = R.drawable.ic_storage) { go(internal) }) + volumeItems(activity, ::go)
    views.showMenu(R.string.choose_storage, null, items)
}
