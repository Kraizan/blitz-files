package app.blitzfiles.search

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Where a download came from: the site of its page, the site it was fetched from, and the app
 * that saved it, those that are known, in that order.
 */
class Origin(val parts: List<String>) {
    companion object {
        private const val VERSION = 1

        /** The host of a web address without "www.", or null for anything else. */
        fun host(address: String?): String? {
            var text = address?.trim() ?: return null
            if (text.startsWith("blob:")) text = text.substring(5)
            val scheme = text.indexOf("://")
            if (scheme < 0) return null
            val kind = text.substring(0, scheme).lowercase()
            if (kind != "http" && kind != "https") return null
            var end = scheme + 3
            while (end < text.length && text[end] !in "/?#") end++
            val authority = text.substring(scheme + 3, end).substringAfterLast('@')
            val host = if (authority.startsWith("[")) authority.substringBefore(']') + "]"
                else authority.substringBefore(':')
            return host.lowercase().trimEnd('.').removePrefix("www.").takeIf { it.isNotEmpty() }
        }

        /** Null if nothing is known. */
        fun of(referer: String?, download: String?, app: String?): Origin? {
            val parts = listOfNotNull(host(referer), host(download), app?.replace('\n', ' '))
                .filter { it.isNotBlank() }.distinct()
            return if (parts.isEmpty()) null else Origin(parts)
        }

        fun write(origins: Map<String, Origin>, to: OutputStream) {
            val out = DataOutputStream(to)
            out.writeInt(VERSION)
            out.writeInt(origins.size)
            for ((path, origin) in origins) {
                out.writeUTF(path)
                out.writeByte(origin.parts.size)
                origin.parts.forEach(out::writeUTF)
            }
            out.flush()
        }

        /** What [write] wrote. Throws on anything else. */
        fun read(from: InputStream): Map<String, Origin> {
            val input = DataInputStream(from)
            require(input.readInt() == VERSION)
            val count = input.readInt()
            val origins = HashMap<String, Origin>()
            repeat(count) {
                val path = input.readUTF()
                origins[path] = Origin(List(input.readByte().toInt()) { input.readUTF() })
            }
            return origins
        }
    }
}
