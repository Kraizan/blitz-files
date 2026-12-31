package app.blitzfiles.external

/** The most files one share or pick takes. */
const val MOST_ITEMS = 1_000

private const val SEND = "android.intent.action.SEND"
private const val SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
private const val GET_CONTENT = "android.intent.action.GET_CONTENT"
private const val VIEW = "android.intent.action.VIEW"
const val ANY = "*/*"

/** What another app asks of Blitz. */
sealed class Request {
    /** Keep these files in a folder the user chooses. */
    class Save(val uris: List<String>) : Request()
    /** Let the user choose a file of one of [types]. */
    class Choose(val types: List<String>, val multiple: Boolean) : Request()
    class Show(val uri: String, val type: String?) : Request()
    /** Nothing Blitz does. [tooMany] says why, if that is why. */
    class Refused(val tooMany: Boolean = false) : Request()
}

/** Only these name a file to read. */
fun isReadable(uri: String): Boolean =
    uri.startsWith("content://") || uri.startsWith("file:///")

/** Decides what an intent asks for, from what it holds. Needs no Android. */
fun classify(
    action: String?, type: String?, data: String?, streams: List<String>,
    mimeTypes: List<String>?, multiple: Boolean,
): Request = when (action) {
    SEND, SEND_MULTIPLE -> when {
        streams.size > MOST_ITEMS -> Request.Refused(tooMany = true)
        // All or nothing: saving some of them would look like all.
        streams.isEmpty() || !streams.all(::isReadable) -> Request.Refused()
        else -> Request.Save(streams)
    }
    GET_CONTENT -> Request.Choose(
        mimeTypes?.filter { '/' in it }?.takeIf { it.isNotEmpty() }
            ?: listOf(type?.takeIf { '/' in it } ?: ANY),
        multiple)
    VIEW -> if (data != null && isReadable(data)) Request.Show(data, type) else Request.Refused()
    else -> Request.Refused()
}

/** Whether a file of [type], null if unknown, is one of [wanted]. */
fun accepts(wanted: List<String>, type: String?): Boolean = wanted.any { want ->
    val asked = want.substringBefore(';').trim().lowercase()
    when {
        asked == ANY || asked == "*" -> true
        type == null -> false
        asked.endsWith("/*") -> type.lowercase().startsWith(asked.dropLast(1))
        else -> type.equals(asked, ignoreCase = true)
    }
}
