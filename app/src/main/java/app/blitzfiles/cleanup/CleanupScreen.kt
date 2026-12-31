package app.blitzfiles.cleanup

import android.app.Activity
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.apps.UnusedEntry
import app.blitzfiles.browse.Empty
import app.blitzfiles.browse.EmptyState
import app.blitzfiles.browse.ScreenHeader
import app.blitzfiles.browse.Shape
import app.blitzfiles.core.DOT
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.asButton
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.tintedIcon
import app.blitzfiles.design.title
import app.blitzfiles.design.twoLines
import app.blitzfiles.home.Category

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** The sections of "Free up space", biggest first, each with what deleting it would give back. */
class CleanupScreen(
    private val activity: Activity,
    private val onOpen: (Category) -> Unit,
    private val onOpenBin: () -> Unit,
) {
    private val header = ScreenHeader(activity).apply {
        title.id = View.NO_ID
        title.title(activity.getString(R.string.free_up_space))
    }

    private fun words(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(activity.getColor(color))
        setPadding(activity.dp(Space.EDGE), activity.dp(Space.SMALL), activity.dp(Space.EDGE),
            activity.dp(Space.SMALL))
    }

    private val note = words(Style.DETAIL, R.color.ink_soft).apply { setText(R.string.cleanup_note) }
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val looking = words(Style.BODY, R.color.ink_soft).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private val art by lazy { TypeArt(activity) }

    /** Shows the screen again with what it was last shown, when the apps' numbers arrive. */
    private var again = {}
    private val apps = UnusedEntry(activity) { again() }

    private val list = ScrollView(activity).apply {
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(note)
            addView(rows)
            addView(looking)
            // The message lies over the foot.
            addView(View(activity), MATCH, activity.dp(Frame.MESSAGE + Space.EDGE))
        })
    }

    private var nothing: EmptyState? = null

    val view = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(activity.getColor(R.color.background))
        // Keeps touches off what is underneath.
        isClickable = true
        apps.follow(this)
        addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    private class Entry(
        val name: Int, val bytes: Long, val line: String, val icon: () -> Drawable,
        val open: () -> Unit,
    )

    private fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)

    private fun entries(findings: Findings, bin: Long, comparing: Boolean): List<Entry> {
        fun files(count: Int) = activity.resources.getQuantityString(R.plurals.files, count, count)
        fun icon(id: Int): () -> Drawable = { activity.tintedIcon(id) }
        fun section(
            section: Section, category: Category, line: String?,
            /** Said even of no files yet, while they are still looked for. */
            pending: Boolean = false, icon: () -> Drawable,
        ): Entry? {
            val count = findings.count(section)
            if (count == 0 && !pending) return null
            val counted = when {
                count == 0 -> line.orEmpty()
                line == null -> files(count)
                else -> "${files(count)}$DOT$line"
            }
            return Entry(category.label, findings.bytes(section), counted, icon) { onOpen(category) }
        }
        val similar = section(Section.SIMILAR, Category.SIMILAR_PHOTOS,
            activity.getString(if (comparing) R.string.similar_still_looking
                else R.string.similar_photos_line), comparing, icon(R.drawable.ic_image))
        val sorted = listOfNotNull(
            section(Section.DUPLICATES, Category.DUPLICATES, null, icon = icon(R.drawable.ic_copy)),
            section(Section.LARGE, Category.LARGE_FILES,
                activity.getString(R.string.large_files_line), icon = icon(R.drawable.ic_storage)),
            section(Section.OLD_DOWNLOADS, Category.OLD_DOWNLOADS,
                activity.getString(R.string.old_downloads_line),
                icon = icon(R.drawable.ic_download)),
            section(Section.OLD_FILES, Category.OLD_FILES,
                activity.getString(R.string.old_files_line), icon = icon(R.drawable.ic_recent)),
            section(Section.APKS, Category.SPARE_APKS, null) {
                BitmapDrawable(activity.resources, art.of(ICON_APK, "a.apk", false))
            },
            if (bin > 0) Entry(R.string.recycle_bin, bin, "", icon(R.drawable.ic_delete), onOpenBin)
            else null,
            Entry(R.string.unused_apps, apps.bytes, apps.line, icon(R.drawable.ic_apps), apps::open),
        ).sortedByDescending { it.bytes }.toMutableList()
        // Similar photos stand after the duplicates, whatever their size.
        if (similar != null) {
            val after = sorted.indexOfFirst { it.name == Category.DUPLICATES.label }
            sorted.add(if (after >= 0) after + 1
                else sorted.indexOfFirst { it.bytes <= similar.bytes }.takeIf { it >= 0 }
                    ?: sorted.size, similar)
        }
        return sorted
    }

    /** A section's row, changed in place so that TalkBack and a finger keep theirs. */
    private class Row(val view: View, val words: TextView, val figure: TextView) {
        var shown: Pair<Long, String>? = null
    }

    private val made = HashMap<Int, Row>()

    fun show(findings: Findings, bin: Long, scanning: Boolean, known: Boolean, comparing: Boolean) {
        again = { show(findings, bin, scanning, known, comparing) }
        val entries = entries(findings, bin, comparing)
        val total = findings.total(bin)
        header.line.text = if (total > 0) {
            activity.getString(R.string.cleanup_total, size(total))
        } else {
            ""
        }
        // Only when there is nothing from before to show meanwhile.
        looking.visibility = if (scanning && !known) View.VISIBLE else View.GONE
        val words = activity.getString(if (findings.has(Section.LARGE))
            R.string.cleanup_looking_duplicates else R.string.cleanup_looking)
        if (looking.text.toString() != words) looking.text = words
        // The row of apps is always there.
        val empty = entries.size == 1 && !apps.worthShowing && !comparing && (known || !scanning)
        if (empty && nothing == null) {
            nothing = EmptyState(activity).also {
                it.show(Empty(R.string.nothing_to_free, R.string.nothing_to_free_line, Shape.BIN))
                view.addView(it, LinearLayout.LayoutParams(MATCH, 0, 1f))
            }
        }
        nothing?.visibility = if (empty) View.VISIBLE else View.GONE
        list.visibility = if (empty) View.GONE else View.VISIBLE
        place(entries)
    }

    /** Rows stay where they are for the visit; a new one goes where it belongs among them. */
    private fun place(entries: List<Entry>) {
        val names = entries.mapTo(HashSet()) { it.name }
        made.entries.removeAll { (name, row) ->
            (name !in names).also { gone -> if (gone) rows.removeView(row.view) }
        }
        entries.forEachIndexed { i, entry ->
            val row = made.getOrPut(entry.name) {
                row(entry).also { rows.addView(it.view, minOf(i, rows.childCount),
                    LinearLayout.LayoutParams(MATCH, WRAP)) }
            }
            fill(row, entry)
        }
    }

    private fun fill(row: Row, entry: Entry) {
        val next = entry.bytes to entry.line
        if (row.shown == next) return
        row.shown = next
        val name = activity.getString(entry.name)
        // Nothing found yet is no size to say.
        val waiting = entry.bytes < 0 ||
            entry.bytes == 0L && entry.name == Category.SIMILAR_PHOTOS.label
        val bytes = if (!waiting) {
            size(entry.bytes)
        } else {
            ""
        }
        row.words.text = if (entry.line.isEmpty()) name
        else twoLines(name, entry.line, activity.getColor(R.color.ink_soft))
        row.figure.text = bytes
        row.view.contentDescription = if (bytes.isEmpty()) {
            activity.getString(R.string.cleanup_row_waiting, name, entry.line)
        } else {
            activity.getString(R.string.cleanup_row, name, bytes, entry.line)
        }
    }

    private fun row(entry: Entry): Row {
        val words = TextView(activity).apply {
            textSize = Style.BODY
            typeface = Style.MEDIUM
            setTextColor(activity.getColor(R.color.ink))
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = activity.dp(Space.PICTURE_GAP)
            val side = activity.dp(Space.PICTURE)
            val icon = entry.icon()
            // A line icon sits inside the room a picture has, so that the words line up.
            val inset = if (icon is BitmapDrawable) 0 else (side - activity.dp(Style.ICON)) / 2
            val framed = android.graphics.drawable.InsetDrawable(icon, inset)
            framed.setBounds(0, 0, side, side)
            setCompoundDrawablesRelative(framed, null, null, null)
        }
        val figure = TextView(activity).apply {
            textSize = Style.BODY
            typeface = Style.BOLD
            setTextColor(activity.getColor(R.color.ink))
            setPadding(activity.dp(Space.SMALL), 0, 0, 0)
        }
        val view = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dp(Space.ROW)
            setPadding(activity.dp(Space.EDGE), activity.dp(Space.SMALL), activity.dp(Space.EDGE),
                activity.dp(Space.SMALL))
            foreground = activity.pressTint()
            isClickable = true
            isFocusable = true
            setOnClickListener { entry.open() }
            asButton()
            addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(figure, WRAP, WRAP)
        }
        for (i in 0 until view.childCount) {
            view.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return Row(view, words, figure)
    }
}
