package app.blitzfiles.cleanup

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.browse.Empty
import app.blitzfiles.browse.EmptyState
import app.blitzfiles.browse.ScreenHeader
import app.blitzfiles.browse.Shape
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.design.Frame
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TypeArt
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.title
import app.blitzfiles.design.tintedIcon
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
        addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    private class Entry(
        val name: Int, val bytes: Long, val line: String, val icon: () -> Drawable,
        val open: () -> Unit,
    )

    private fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)

    private fun entries(findings: Findings, bin: Long): List<Entry> {
        fun files(count: Int) = activity.resources.getQuantityString(R.plurals.files, count, count)
        fun icon(id: Int): () -> Drawable = { activity.tintedIcon(id) }
        fun section(
            section: Section, category: Category, line: String?, icon: () -> Drawable,
        ): Entry? {
            val count = findings.count(section)
            if (count == 0) return null
            val counted = if (line == null) files(count) else "${files(count)} \u00b7 $line"
            return Entry(category.label, findings.bytes(section), counted, icon) { onOpen(category) }
        }
        val similar = section(Section.SIMILAR, Category.SIMILAR_PHOTOS,
            activity.getString(R.string.similar_photos_line), icon(R.drawable.ic_image))
        val sorted = listOfNotNull(
            section(Section.DUPLICATES, Category.DUPLICATES, null, icon(R.drawable.ic_copy)),
            section(Section.LARGE, Category.LARGE_FILES,
                activity.getString(R.string.large_files_line), icon(R.drawable.ic_storage)),
            section(Section.OLD_DOWNLOADS, Category.OLD_DOWNLOADS,
                activity.getString(R.string.old_downloads_line),
                icon(R.drawable.ic_download)),
            section(Section.APKS, Category.SPARE_APKS, null) {
                BitmapDrawable(activity.resources, art.of(ICON_APK, "a.apk", false))
            },
            if (bin > 0) Entry(R.string.recycle_bin, bin, "", icon(R.drawable.ic_delete), onOpenBin)
            else null,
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

    private var shown = ""

    fun show(findings: Findings, bin: Long, scanning: Boolean, comparing: String?) {
        val entries = entries(findings, bin)
        val surveyed = findings.has(Section.LARGE)
        val total = findings.total(bin)
        header.line.text = if (total > 0) {
            activity.getString(R.string.cleanup_total, size(total))
        } else {
            ""
        }
        looking.visibility = if (scanning || comparing != null) View.VISIBLE else View.GONE
        // A count that keeps changing isn't read out each time.
        looking.accessibilityLiveRegion = if (scanning) View.ACCESSIBILITY_LIVE_REGION_POLITE
            else View.ACCESSIBILITY_LIVE_REGION_NONE
        looking.text = when {
            !scanning -> comparing
            surveyed -> activity.getString(R.string.cleanup_looking_duplicates)
            else -> activity.getString(R.string.cleanup_looking)
        }
        val empty = !scanning && comparing == null && entries.isEmpty()
        if (empty && nothing == null) {
            nothing = EmptyState(activity).also {
                it.show(Empty(R.string.nothing_to_free, R.string.nothing_to_free_line, Shape.BIN))
                view.addView(it, LinearLayout.LayoutParams(MATCH, 0, 1f))
            }
        }
        nothing?.visibility = if (empty) View.VISIBLE else View.GONE
        list.visibility = if (empty) View.GONE else View.VISIBLE
        // Rebuilt only when something differs, so that TalkBack keeps its place.
        val next = entries.joinToString("|") { "${it.name} ${it.bytes} ${it.line}" }
        if (next == shown) return
        shown = next
        rows.removeAllViews()
        entries.forEach { rows.addView(row(it), MATCH, WRAP) }
    }

    @SuppressLint("SetTextI18n")
    private fun row(entry: Entry): View = LinearLayout(activity).apply {
        val name = activity.getString(entry.name)
        val bytes = size(entry.bytes)
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = activity.dp(Space.ROW)
        setPadding(activity.dp(Space.EDGE), activity.dp(Space.SMALL), activity.dp(Space.EDGE),
            activity.dp(Space.SMALL))
        foreground = activity.pressTint()
        isClickable = true
        isFocusable = true
        contentDescription = activity.getString(R.string.cleanup_row, name, bytes, entry.line)
        setOnClickListener { entry.open() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
        addView(TextView(activity).apply {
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
            text = if (entry.line.isEmpty()) name else SpannableString("$name\n${entry.line}").apply {
                val at = name.length + 1
                setSpan(RelativeSizeSpan(Style.DETAIL / Style.BODY), at, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(activity.getColor(R.color.ink_soft)), at, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(TextView(activity).apply {
            textSize = Style.BODY
            typeface = Style.BOLD
            setTextColor(activity.getColor(R.color.ink))
            text = bytes
            setPadding(activity.dp(Space.SMALL), 0, 0, 0)
        }, WRAP, WRAP)
        for (i in 0 until childCount) {
            getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
}
