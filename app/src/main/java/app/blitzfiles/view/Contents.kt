package app.blitzfiles.view

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import app.blitzfiles.R
import app.blitzfiles.core.Work
import app.blitzfiles.view.pdf.PdfPreviews
import app.blitzfiles.view.pdf.PdfView
import app.blitzfiles.view.text.TextContentView

/** Keeps [view] clear of the bars. */
private fun between(view: View, top: Int, bottom: Int) {
    val params = view.layoutParams as? FrameLayout.LayoutParams ?: return
    if (params.topMargin == top && params.bottomMargin == bottom) return
    params.topMargin = top
    params.bottomMargin = bottom
    view.layoutParams = params
}

/** A PDF alone in the frame. */
class PdfContent(private val context: Context, private val page: Int = 0) : Content {
    override val view = PdfView(context)

    override fun show(path: ByteArray, events: ContentEvents) {
        view.onTap = events::tapped
        view.onInfo = { page, pages ->
            events.info(context.getString(R.string.pdf_page_of, page, pages))
        }
        view.onFailed = { events.failed(it) }
        view.open(path, null, page)
        val asked = ++opened
        // The stored picture is of page 1.
        if (page > 0) return
        Work.stat.execute {
            val first = PdfPreviews.stored(context.applicationContext, path) ?: return@execute
            Work.main.post { if (asked == opened) view.preview(first) }
        }
    }

    override fun insets(top: Int, bottom: Int) = between(view, top, bottom)

    override fun release() {
        opened++
        view.close()
    }

    private var opened = 0
}

/** A text or a table alone in the frame. */
class TextContent(context: Context) : Content {
    override val view = TextContentView(context)
    override val themed = true

    override var wrap: Boolean?
        get() = if (view.isTable) null else view.wrap
        set(on) {
            if (on != null) view.wrap = on
        }

    override fun show(path: ByteArray, events: ContentEvents) {
        view.onTap = events::tapped
        view.onInfo = events::info
        view.onFailed = { events.failed(it) }
        view.open(path)
    }

    override fun insets(top: Int, bottom: Int) = between(view, top, bottom)

    override fun release() = view.close()
}
