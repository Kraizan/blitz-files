package app.blitzfiles.design

import android.content.Context
import android.graphics.Typeface
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.core.Perf
import java.util.concurrent.FutureTask

/**
 * The display face, for figures and titles only. It is read off the main thread from the start of
 * the process; whatever draws first waits for what is left of that, so nothing swaps later.
 */
object Fonts {
    private var loading: FutureTask<Typeface>? = null

    /** How long reading it took, and how long the main thread waited for it, or negative. */
    @Volatile
    var loadMs = ""
        private set

    @Synchronized
    fun load(context: Context): FutureTask<Typeface> = loading ?: FutureTask {
        val start = Perf.now()
        context.resources.getFont(R.font.dela).also { loadMs = Perf.ms(start) }
    }.also {
        loading = it
        Thread(it, "blitz-font").start()
    }

    /** The subset the app ships: printable ASCII and a few marks. */
    fun covers(text: CharSequence) = text.all { it in ' '..'~' || it in "\u00b7\u2026\u2019\u203a" }

    /** The face for [text] as a whole: the system's bold where ours lacks a letter. */
    fun face(context: Context, text: CharSequence): Typeface =
        if (covers(text)) load(context.applicationContext).get() else Style.BOLD
}

/** Sets a title, in the display face if it can be. */
fun TextView.title(value: CharSequence) {
    val face = Fonts.face(context, value)
    if (typeface !== face) typeface = face
    text = value
}
