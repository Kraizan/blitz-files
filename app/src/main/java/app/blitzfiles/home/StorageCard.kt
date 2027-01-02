package app.blitzfiles.home

import android.annotation.SuppressLint
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.R
import app.blitzfiles.design.MATCH
import app.blitzfiles.design.Radius
import app.blitzfiles.design.Space
import app.blitzfiles.design.StorageBar
import app.blitzfiles.design.Style
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.WRAP
import app.blitzfiles.design.dp
import app.blitzfiles.design.onFingerDown
import app.blitzfiles.design.pressRounded
import app.blitzfiles.design.roundedColor
import app.blitzfiles.design.style
import app.blitzfiles.design.surface

/** A legend's square, and an entry's least height, dp. */
private const val SQUARE = 8
private const val ENTRY_HIGH = 48
/** Below this share of the storage free, it is almost full. */
private const val ALMOST_FULL = 0.05

/** A part of the bar and its legend: [size] is its place in [HomeData.sizes], or -1 for apps. */
enum class StoragePart(
    val label: Int, val color: Int, val size: Int, val category: Category?,
    /** Its name in the legend, where there is room for three in a line. */
    val legend: Int = label,
) {
    APPS(R.string.apps, R.color.storage_apps, -1, null),
    VIDEOS(R.string.videos, R.color.storage_video, 1, Category.VIDEOS),
    IMAGES(R.string.images, R.color.storage_image, 0, Category.IMAGES),
    AUDIO(R.string.audio, R.color.storage_audio, 2, Category.AUDIO),
    OTHER(R.string.other, R.color.storage_other, 4, Category.OTHER),
    DOCUMENTS(R.string.documents, R.color.storage_document, 3, Category.DOCUMENTS,
        R.string.documents_short);

    companion object {
        /** The bytes of each part: apps and system are what the files leave of the used space. */
        fun bytes(data: HomeData): LongArray {
            var known = 0L
            for (size in data.sizes) known += size
            return LongArray(entries.size) {
                val at = entries[it].size
                if (at >= 0) data.sizes[at] else maxOf(0L, data.total - data.free - known)
            }
        }
    }
}

/**
 * Home's storage: how much is free, the bar of what takes the rest and its legend. The card opens
 * Free up space; each entry of the legend lists its kind.
 */
@SuppressLint("ViewConstructor")
class StorageCard(
    context: Context, onFree: () -> Unit,
    private val onOpen: (Category) -> Unit,
    onPress: (Category) -> Unit,
    onAbort: () -> Unit,
    /** Apps and system were pressed, with their size. */
    private val onApps: (size: String) -> Unit,
) : LinearLayout(context) {
    private val figure = TextView(context).apply { style(TextStyle.HERO) }
    private val unit = TextView(context).apply { style(TextStyle.SUBJECT) }
    private val total = TextView(context).apply { style(TextStyle.DETAIL) }
    private val bar = StorageBar(context)
    private var bytes = LongArray(StoragePart.entries.size)

    private val entries = StoragePart.entries.map { part ->
        TextView(context).apply {
            style(TextStyle.LABEL, R.color.ink)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = context.dp(ENTRY_HIGH)
            setCompoundDrawablesRelative(context.roundedColor(context.getColor(part.color), Radius.DOT)
                .apply { setBounds(0, 0, context.dp(SQUARE), context.dp(SQUARE)) }, null, null, null)
            compoundDrawablePadding = context.dp(Space.SMALL) * 3 / 4
            foreground = context.pressRounded(Radius.MARK)
            text = context.getString(part.legend)
            isFocusable = true
            val category = part.category
            setOnClickListener {
                if (category != null) onOpen(category)
                else onApps(Formatter.formatShortFileSize(context, bytes[part.ordinal]))
            }
            // The listing starts as the finger goes down.
            if (category != null) onFingerDown(onAbort) { onPress(category) }
        }
    }

    init {
        orientation = VERTICAL
        surface()
        setPadding(context.dp(Space.EDGE), context.dp(Space.SMALL), context.dp(Space.EDGE),
            context.dp(Space.TIGHT))
        isFocusable = true
        setOnClickListener { onFree() }

        val top = LinearLayout(context).apply { isBaselineAligned = true }
        top.addView(figure)
        top.addView(unit, LayoutParams(0, WRAP, 1f).apply {
            marginStart = context.dp(Space.SMALL)
            marginEnd = context.dp(Space.SMALL)
        })
        top.addView(total)
        addView(top, MATCH, WRAP)
        addView(bar, MATCH, WRAP)

        // The first line's targets reach up around the bar, which takes no touches of its own.
        addView(LegendGrid(context, entries), LayoutParams(MATCH, WRAP).apply {
            topMargin = -context.dp(Space.EDGE)
        })
    }

    /** Null, or a storage not yet counted, leaves the unknown numbers blank. */
    fun show(data: HomeData?) {
        if (data == null) {
            figure.text = " "
            return
        }
        val free = Formatter.formatShortFileSize(context, data.free)
        // "79 GB": the number large, its unit with the words.
        val cut = free.lastIndexOfAny(charArrayOf(' ', '\u00a0'))
        val low = data.free < data.total * ALMOST_FULL
        figure.text = if (cut < 0) free else free.substring(0, cut)
        figure.setTextColor(context.getColor(if (low) R.color.danger else R.color.ink))
        val words = context.getString(R.string.free_figure,
            if (cut < 0) "" else free.substring(cut + 1)).trim()
        unit.text = if (low) words + "\n" + context.getString(R.string.almost_full) else words
        unit.setTextColor(context.getColor(if (low) R.color.danger else R.color.ink))
        val size = Formatter.formatShortFileSize(context, data.total)
        total.text = context.getString(R.string.of_total, size)
        contentDescription = context.getString(R.string.free_up_space) + ", " +
            context.getString(R.string.free_sentence, free, size)
        if (!data.counted) return
        bytes = StoragePart.bytes(data)
        bar.show(bytes, IntArray(bytes.size) { StoragePart.entries[it].color }, data.total)
        StoragePart.entries.forEachIndexed { i, part ->
            val value = Formatter.formatShortFileSize(context, bytes[i])
            // A screen reader gets the whole name.
            entries[i].contentDescription = context.getString(part.label) + " " + value
            entries[i].text = SpannableStringBuilder(context.getString(part.legend)).apply {
                append(' ')
                val from = length
                append(value)
                setSpan(TypefaceSpan(Style.BOLD), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}
