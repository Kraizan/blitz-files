package app.blitzfiles.cleanup

import app.blitzfiles.NativeCore
import app.blitzfiles.core.packList
import app.blitzfiles.core.storageRootPath

/**
 * Those of [items] that storage still has with the size and time they were compared with: nothing
 * else is offered. Off the main thread.
 */
fun unchanged(items: List<Item>): List<Item> {
    if (items.isEmpty()) return items
    val values = LongArray(items.size * 2)
    val read = NativeCore.statEntries(storageRootPath().toByteArray(),
        packList(items.map { it.path }), 0, items.size, values)
    return items.filterIndexed { i, item ->
        i < read && values[i * 2] == item.size && values[i * 2 + 1] == item.time
    }
}
