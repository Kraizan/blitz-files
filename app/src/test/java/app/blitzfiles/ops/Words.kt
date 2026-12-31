package app.blitzfiles.ops

import android.content.res.Resources
import app.blitzfiles.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** The app's own English words, read from its resource files, for tests without a phone. */
@Suppress("DEPRECATION")
class Words : Resources(null, null, null) {
    private val strings = HashMap<String, String>()
    private val plurals = HashMap<String, Map<String, String>>()

    init {
        val files = File("src/main/res/values").listFiles { _, name -> name.startsWith("strings") }!!
        for (file in files) {
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            each(root.documentElement, "string") { strings[it.getAttribute("name")] = text(it) }
            each(root.documentElement, "plurals") { plural ->
                val items = HashMap<String, String>()
                each(plural, "item") { items[it.getAttribute("quantity")] = text(it) }
                plurals[plural.getAttribute("name")] = items
            }
        }
    }

    private fun each(parent: Element, tag: String, run: (Element) -> Unit) {
        val found = parent.getElementsByTagName(tag)
        for (i in 0 until found.length) run(found.item(i) as Element)
    }

    private fun text(element: Element) = element.textContent
        .replace("\\'", "'").replace("\\u00b7", "\u00b7").replace("\\\"", "\"")

    private fun name(of: Class<*>, id: Int) = of.fields.first { it.getInt(null) == id }.name

    override fun getString(id: Int): String = strings.getValue(name(R.string::class.java, id))

    override fun getString(id: Int, vararg formatArgs: Any?): String =
        String.format(java.util.Locale.US, getString(id), *formatArgs)

    override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String {
        val items = plurals.getValue(name(R.plurals::class.java, id))
        val item = items[if (quantity == 1) "one" else "other"] ?: items.getValue("other")
        return String.format(java.util.Locale.US, item, *formatArgs)
    }
}

/** A finished operation on [outcomes].size files or folders. */
fun finished(
    kind: OpKind, vararg outcomes: Outcome, conflict: Conflict = Conflict.SKIP,
    folders: List<Boolean> = List(outcomes.size) { false }, stop: Stop? = null,
    stamps: List<ByteArray> = emptyList(), lost: String? = null,
): Finished {
    val sources = outcomes.indices.map { "/s/from/f$it".toByteArray() }
    val names = outcomes.indices.map { "f$it".toByteArray() }
    val plan = Plan(kind, sources, names, folders, dest = "/s/Backup".toByteArray(),
        conflict = conflict)
    return Finished(plan, outcomes.toList(), stop, lost, stamps)
}

fun done(path: String = "/s/Backup/f") = Outcome.Done(path.toByteArray())
