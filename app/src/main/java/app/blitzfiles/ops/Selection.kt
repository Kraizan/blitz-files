package app.blitzfiles.ops

import app.blitzfiles.core.Listing
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.keyOf

/** One selected file or folder, held by its path, never by its position. */
class Picked(val path: ByteArray, val type: Int) {
    val folder get() = type == PackedList.DIRECTORY
    /** Bytes, or negative until known. */
    var size = -1L
}

/** What is selected. Every selected entry is one that the list shows. Main thread only. */
class Selection {
    private val items = LinkedHashMap<String, Picked>()
    /** Which list this belongs to, as [scopeOf] gives it. */
    var scope = ""
        private set

    var bytes = 0L
        private set
    var folders = 0
        private set
    /** Files whose size isn't known yet. */
    var unsized = 0
        private set
    /** What the folders added up so far hold, and how many they are. */
    var folderBytes = 0L
        private set
    var sizedFolders = 0
        private set

    /**
     * Started by holding a card on home, with nothing done with it yet: leaving it goes back
     * there.
     */
    var fromHome = false

    /** What may be selected, where not everything may. */
    var only: ((Listing, Int) -> Boolean)? = null

    /** Back or the X. Returns whether home is where to go then. */
    fun dismiss(): Boolean {
        val home = fromHome
        clear()
        return home
    }

    val count get() = items.size
    val active get() = items.isNotEmpty()

    fun all(): List<Picked> = items.values.toList()

    fun has(listing: Listing, i: Int) = items.containsKey(keyOf(listing.path(i)))

    fun contains(key: String) = items.containsKey(key)

    fun get(key: String) = items[key]

    /** Selects or deselects entry [i]. Returns the new entry if one was added. */
    fun set(listing: Listing, i: Int, on: Boolean): Picked? {
        val path = listing.path(i)
        val key = keyOf(path)
        if (!on) {
            remove(key)
            return null
        }
        if (items.containsKey(key) || only?.invoke(listing, i) == false) return null
        scope = scopeOf(listing)
        val item = Picked(path, listing.list.type(i))
        items[key] = item
        if (item.folder) folders++ else {
            val known = listing.size(i)
            if (known >= 0) {
                item.size = known
                bytes += known
            } else {
                unsized++
            }
        }
        return item
    }

    fun setSize(item: Picked, size: Long) {
        // It may have been deselected, or selected afresh, while its size was read.
        if (item.folder || item.size >= 0 || items[keyOf(item.path)] !== item) return
        item.size = size
        bytes += size
        unsized--
    }

    fun setFolderSize(item: Picked, size: Long) {
        if (!item.folder || item.size >= 0 || size < 0 || items[keyOf(item.path)] !== item) return
        item.size = size
        folderBytes += size
        sizedFolders++
    }

    fun remove(key: String) {
        val item = items.remove(key) ?: return
        when {
            item.folder -> {
                folders--
                if (item.size >= 0) {
                    folderBytes -= item.size
                    sizedFolders--
                }
            }
            item.size < 0 -> unsized--
            else -> bytes -= item.size
        }
    }

    fun clear() {
        fromHome = false
        items.clear()
        bytes = 0
        folders = 0
        unsized = 0
        folderBytes = 0
        sizedFolders = 0
    }

    /** Drops what [listing] no longer has. Returns how many were dropped. */
    fun prune(listing: Listing): Int {
        if (!active || scope != scopeOf(listing) || listing.list.error != 0) return 0
        val present = HashSet<String>(items.size * 2)
        for (i in 0 until listing.list.count) {
            val key = keyOf(listing.path(i))
            if (items[key]?.type == listing.list.type(i)) present.add(key)
        }
        val gone = items.keys.filter { it !in present }
        gone.forEach(::remove)
        return gone.size
    }

    companion object {
        fun scopeOf(listing: Listing) = listing.place?.let(::keyOf) ?: "?"
    }
}

/** A copy, move or restore waiting for its destination. The items are fixed. */
class Pick(
    val kind: OpKind,
    /** The items' paths, or their ids for a restore. */
    val sources: List<ByteArray>,
    /** The name of each, and whether it is a folder. */
    val names: List<ByteArray>,
    val folders: List<Boolean>,
    /** For a restore: where each item was, or null if unknown. */
    val places: List<ByteArray?> = emptyList(),
    /** For a restore: where the bin holds each item, which says on which volume. */
    val held: List<ByteArray> = emptyList(),
    /** For extracting: the paths inside the archive, empty for all, and its password. */
    val inner: List<ByteArray> = emptyList(),
    val secret: ByteArray? = null,
    val innerFolders: List<Boolean> = emptyList(),
    /** For keeping what another app shares: what takes the folder chosen. */
    val saving: SaveTarget? = null)

/** The folder picker used for files that are not yet on storage. */
class SaveTarget(
    /** The size of each file, or -1 where the other app doesn't say. */
    val sizes: List<Long>,
    /** Leaves out the file at an index, and asks for the folder again. */
    val remove: (Int) -> Unit,
    val save: (dest: ByteArray) -> Unit,
    val cancelled: () -> Unit,
)

/** What outlives the activity: a theme or font size change keeps it. */
object Session {
    val selection = Selection()
    var pick: Pick? = null
    var binOpen = false
    /** The search text, across a change of theme or font size. */
    var query = ""
    /** The collections selected on the screen of them, by id. */
    val collectionsPicked = LinkedHashSet<String>()
    /** The selected items in the recycle bin, by id. */
    val binSelected = LinkedHashSet<String>()

    /**
     * Leaves the recycle bin with its selection, as everything that goes somewhere else does.
     * Not while a destination is being chosen for a restore: that comes back to it. True if it
     * was open.
     */
    fun leaveBin(): Boolean {
        if (pick != null || !binOpen) return false
        binOpen = false
        binSelected.clear()
        return true
    }

    fun clear() {
        selection.clear()
        pick = null
        binOpen = false
        binSelected.clear()
        collectionsPicked.clear()
        query = ""
    }
}
