package app.blitzfiles.groups

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

private const val VERSION = 1
/** A group under a new key is the one the user chose about if this share of it was in it. */
private const val SAME_GROUP = 0.5

/** What the user chose about one group. */
class Record(val key: String) {
    /** The name it was last shown under, and the one the user gave it. */
    var title = ""
    var renamed: String? = null
    var hidden = false
    /** The key of the group it was merged into. */
    var into: String? = null
    /** Files that don't belong here. */
    val removed = HashSet<String>()
    /** The files it last had, to know it again by. */
    var had: Set<String> = emptySet()
    var opened = 0L
}

/** A search, with its filters, kept as a group that keeps filling itself. */
class SavedSearch(val id: String, var name: String, val query: String, val filters: String)

class Choices {
    val records = LinkedHashMap<String, Record>()
    val saved = ArrayList<SavedSearch>()

    fun record(key: String) = records.getOrPut(key) { Record(key) }

    fun write(to: OutputStream) {
        val out = DataOutputStream(to)
        fun strings(all: Set<String>) {
            out.writeInt(all.size)
            all.forEach(out::writeUTF)
        }
        out.writeInt(VERSION)
        out.writeInt(records.size)
        for (r in records.values) {
            out.writeUTF(r.key)
            out.writeUTF(r.title)
            out.writeUTF(r.renamed.orEmpty())
            out.writeBoolean(r.hidden)
            out.writeUTF(r.into.orEmpty())
            strings(r.removed)
            strings(r.had)
            out.writeLong(r.opened)
        }
        out.writeInt(saved.size)
        for (s in saved) {
            out.writeUTF(s.id)
            out.writeUTF(s.name)
            out.writeUTF(s.query)
            out.writeUTF(s.filters)
        }
        out.flush()
    }

    companion object {
        /** Throws if it isn't what [write] wrote. */
        fun read(from: InputStream): Choices {
            val input = DataInputStream(from)
            fun strings() = HashSet<String>().also { set ->
                repeat(input.readInt()) { set.add(input.readUTF()) }
            }
            val choices = Choices()
            require(input.readInt() == VERSION)
            repeat(input.readInt()) {
                val r = choices.record(input.readUTF())
                r.title = input.readUTF()
                r.renamed = input.readUTF().ifEmpty { null }
                r.hidden = input.readBoolean()
                r.into = input.readUTF().ifEmpty { null }
                r.removed.addAll(strings())
                r.had = strings()
                r.opened = input.readLong()
            }
            repeat(input.readInt()) {
                choices.saved.add(SavedSearch(input.readUTF(), input.readUTF(), input.readUTF(),
                    input.readUTF()))
            }
            return choices
        }
    }
}

/** A group as it is shown. */
class ShownGroup(
    val key: String, val name: String, val members: List<Member>, val hidden: Boolean,
    /** The newest of its files, or when it was last opened, whichever is later, in seconds. */
    val recent: Long,
)

/** The groups found, as the user's [choices] make them, the most recently used first. */
fun shownGroups(found: List<FoundGroup>, choices: Choices): List<ShownGroup> {
    val keys = found.mapTo(HashSet()) { it.key }
    // A group whose word changed keeps what was chosen about it.
    fun recordOf(group: FoundGroup): Record? = choices.records[group.key]
        ?: choices.records.values.firstOrNull { r ->
            r.key !in keys && group.members.count { it.id in r.had } >
                group.members.size * SAME_GROUP
        }

    fun target(key: String): String {
        var at = key
        val seen = HashSet<String>()
        while (seen.add(at)) at = choices.records[at]?.into ?: break
        return at
    }

    val names = HashMap<String, String>()
    val members = LinkedHashMap<String, LinkedHashMap<String, Member>>()
    for (group in found) {
        val record = recordOf(group)
        val own = record?.key ?: group.key
        val key = target(own)
        if (key == own) names[key] = group.name
        record?.had = group.members.mapTo(HashSet()) { it.id }
        record?.title = group.name
        val into = members.getOrPut(key, ::LinkedHashMap)
        val removed = record?.removed
        for (member in group.members) {
            if (removed != null && member.id in removed) continue
            into[String(member.path, Charsets.ISO_8859_1)] = member
        }
    }
    return members.mapNotNull { (key, all) ->
        val record = choices.records[key]
        val left = all.values.filter { record == null || it.id !in record.removed }
        if (left.isEmpty()) return@mapNotNull null
        val name = record?.renamed ?: names[key] ?: record?.title ?: return@mapNotNull null
        ShownGroup(key, name, left, record?.hidden == true,
            maxOf(left.maxOf { it.time }, record?.opened ?: 0))
    }.sortedByDescending { it.recent }
}
