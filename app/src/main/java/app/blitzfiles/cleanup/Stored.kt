package app.blitzfiles.cleanup

import app.blitzfiles.cleanup.Frames.readPath
import app.blitzfiles.cleanup.Frames.writePath
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

private const val MAGIC = 0x424c4601
/** A list longer than this is kept as its first files, which are those that matter most. */
private const val MOST_ITEMS = 20_000

/**
 * What was found last, to show at once on the next visit: about 100 bytes a file. With
 * [PhotoMemo]'s file it lives in noBackupFilesDir: Android clears the cache when storage runs
 * low, which is when this screen is wanted, and paths of one phone are of no use to another.
 */
class Stored(
    val sections: Map<Section, List<Item>> = emptyMap(),
    /** What the duplicates were found among, or 0. */
    val duplicatesKey: Long = 0,
    /** Whether the photos have all been compared at least once. */
    val photosDone: Boolean = false,
) {
    /** Whether writing this would say nothing that [other] doesn't. */
    fun sameAs(other: Stored) = duplicatesKey == other.duplicatesKey &&
        photosDone == other.photosDone && sections.keys == other.sections.keys &&
        sections.all { (section, items) -> sameItems(items, other.sections.getValue(section)) }

    fun write(file: File): Boolean {
        val parts = ArrayList<DataOutputStream.() -> Unit>()
        parts.add {
            writeLong(duplicatesKey)
            writeBoolean(photosDone)
        }
        for ((section, items) in sections) parts.add {
            writeUTF(section.name)
            val count = minOf(items.size, MOST_ITEMS)
            writeInt(count)
            for (i in 0 until count) {
                writePath(items[i].path)
                writeLong(items[i].size)
                writeLong(items[i].time)
                writeInt(items[i].set)
            }
        }
        return Frames.write(file, MAGIC, parts)
    }

    companion object {
        /** Nothing if there is no file, or none that can be read. */
        fun read(file: File): Stored {
            val parts = Frames.read(file, MAGIC)
            val sections = HashMap<Section, List<Item>>()
            var key = 0L
            var done = false
            try {
                parts.firstOrNull()?.run {
                    key = readLong()
                    done = readBoolean()
                }
                for (part in parts.drop(1)) part.run {
                    val name = readUTF()
                    val items = List(readInt().coerceIn(0, MOST_ITEMS)) {
                        Item(readPath(), readLong(), readLong(), readInt())
                    }
                    Section.entries.firstOrNull { it.name == name }?.let { sections[it] = items }
                }
            } catch (e: IOException) {
                // What was read before stands.
                key = 0
            }
            // Without its list, the duplicates are looked for again.
            return Stored(sections, if (Section.DUPLICATES in sections) key else 0, done)
        }
    }
}
