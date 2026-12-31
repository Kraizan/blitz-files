package app.blitzfiles.groups

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A file in a group. [id] stays the same when it is moved or renamed. */
class Member(val path: ByteArray, val size: Long, val time: Long) {
    val id get() = "$size:$time"
}

/** A group as the engine found it, before anything the user chose. */
class FoundGroup(val key: String, val name: String, val members: List<Member>)

/** What `NativeDocs.groups` gives. Anything that doesn't read gives no groups. */
fun parseGroups(bytes: ByteArray): List<FoundGroup> = try {
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun chunk() = ByteArray(data.int).also { data.get(it) }
    fun text() = String(chunk(), Charsets.UTF_8)
    val count = data.int
    // A packed error has a negative count.
    List(maxOf(0, count)) {
        val key = text()
        val name = text()
        FoundGroup(key, name, List(data.int) { Member(chunk(), data.long, data.long) })
    }
} catch (e: RuntimeException) {
    emptyList()
}
