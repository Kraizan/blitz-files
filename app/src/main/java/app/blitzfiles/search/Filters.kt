package app.blitzfiles.search

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import app.blitzfiles.R
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_SHEET
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressSlant
import java.io.File
import java.util.Calendar

/** What a chip's height keeps around its words: its insets and their own room, dp. */
private const val CHIP_ROOM = 28

/**
 * The search filters that are on, as bits of one number: the types, four source
 * folders, and at most one time.
 */
object Filters {
    private const val SOURCE_SHIFT = 6
    private const val TIME_SHIFT = 10
    private const val TIMES = 15 shl TIME_SHIFT
    private const val PDF_BIT = 14
    private const val SHEETS_BIT = 15

    private val TYPE_LABELS = intArrayOf(R.string.images, R.string.videos, R.string.audio,
        R.string.documents, R.string.apps, R.string.folders)

    private val SOURCE_LABELS =
        intArrayOf(R.string.whatsapp, R.string.camera, R.string.downloads, R.string.screenshots)

    /** Where each source keeps files, under the storage root. */
    private val SOURCE_FOLDERS = arrayOf(
        StorageFolders.WHATSAPP_MEDIA.toTypedArray(),
        arrayOf(StorageFolders.CAMERA),
        arrayOf(StorageFolders.DOWNLOAD),
        arrayOf(StorageFolders.CAMERA_SCREENSHOTS, StorageFolders.PICTURE_SCREENSHOTS),
    )

    private val TIME_LABELS = intArrayOf(
        R.string.today, R.string.this_week, R.string.this_month, R.string.this_year)

    /** PDF, Images, Videos, Documents, Sheets, Audio, then apps and folders. */
    private val KIND_ORDER = listOf(PDF_BIT, 0, 1, 3, SHEETS_BIT, 2, 4, 5)

    private fun label(bit: Int) = when (bit) {
        PDF_BIT -> R.string.pdf
        SHEETS_BIT -> R.string.sheets
        else -> TYPE_LABELS[bit]
    }

    /** The engine's TYPE_ bits: the six types in place, then PDF and Sheets. */
    fun types(bits: Int) = (bits and 63) or ((bits ushr PDF_BIT and 3) shl 6)

    fun sources(bits: Int) = bits and (15 shl SOURCE_SHIFT)

    fun time(bits: Int) = bits and TIMES

    /**
     * [bits] with chip [bit] turned over. Chips of one group widen each other, so any number can
     * be on, except that a new time replaces the last one.
     */
    fun toggle(bits: Int, bit: Int): Int {
        val one = 1 shl bit
        val others = if (one and TIMES != 0) TIMES and one.inv() else 0
        return (bits and others.inv()) xor one
    }

    /** The chips to show, as (bit, label). [sources] has a bit for each source that exists. */
    fun chips(sources: Int): List<Pair<Int, Int>> =
        KIND_ORDER.map { it to label(it) } +
            SOURCE_LABELS.indices.filter { sources and (1 shl it) != 0 }
                .map { SOURCE_SHIFT + it to SOURCE_LABELS[it] } +
            TIME_LABELS.mapIndexed { i, label -> TIME_SHIFT + i to label }

    /** Which sources exist. Blocking. */
    fun existingSources(root: String): Int = SOURCE_FOLDERS.indices.sumOf { i ->
        if (SOURCE_FOLDERS[i].any { File(root, it).isDirectory }) 1 shl i else 0
    }

    /** The chosen sources' folders, each ended by a zero byte, as the engine takes them. */
    fun sourcePaths(bits: Int, root: String): ByteArray {
        val paths = StringBuilder()
        for (i in SOURCE_FOLDERS.indices) {
            if (bits and (1 shl SOURCE_SHIFT + i) == 0) continue
            SOURCE_FOLDERS[i].forEach { paths.append(root).append('/').append(it).append('\u0000') }
        }
        return paths.toString().toByteArray()
    }

    /** When the chosen time began, in seconds, or 0 without one. */
    fun since(bits: Int): Long {
        val time = time(bits) shr TIME_SHIFT
        if (time == 0) return 0
        val day = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        when (Integer.numberOfTrailingZeros(time)) {
            1 -> while (day.get(Calendar.DAY_OF_WEEK) != day.firstDayOfWeek) {
                day.add(Calendar.DAY_OF_MONTH, -1)
            }
            2 -> day.set(Calendar.DAY_OF_MONTH, 1)
            3 -> day.set(Calendar.DAY_OF_YEAR, 1)
        }
        return day.timeInMillis / 1000
    }

    /** Whether the engine would find no word in [query]. */
    fun isBlank(query: String) = query.all { it in " \t\n\u000c\r/" }
}

/** One scrolling line of chips that turn filters on and off. */
class ChipBar(private val context: Context, private val onToggle: (bit: Int) -> Unit) {
    private val row = LinearLayout(context).apply {
        setPadding(context.dp(Space.EDGE), 0, context.dp(Space.SMALL), 0)
    }

    val view = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }

    private val chips = ArrayList<Pair<Int, TextView>>()
    private var sources = -1
    private var on = 0
    /** The ones that were on when search opened come first, and then nothing moves. */
    private var first = 0

    fun open(bits: Int, existing: Int) {
        first = bits
        show(bits, existing)
        arrange()
        view.scrollTo(0, 0)
    }

    private fun arrange() {
        row.removeAllViews()
        chips.sortedBy { if (first and (1 shl it.first) != 0) 0 else 1 }
            .forEach { row.addView(it.second) }
    }

    /** Makes the chips, or remakes them when the sources that exist are found. */
    fun show(bits: Int, existing: Int) {
        on = bits
        if (existing != sources) {
            sources = existing
            row.removeAllViews()
            chips.clear()
            for ((bit, label) in Filters.chips(existing)) {
                val chip = chip(bit, label)
                chips.add(bit to chip)
                row.addView(chip, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT).apply { marginEnd = context.dp(Space.SMALL) })
            }
            arrange()
        }
        chips.forEach { (bit, chip) -> paint(chip, bit, on and (1 shl bit) != 0) }
    }

    /** The tone of a chip that stands for a kind of file, or null. */
    private fun toneOf(bit: Int): Tone? = when (bit) {
        0 -> Tone.of(ICON_IMAGE)
        1 -> Tone.of(ICON_VIDEO)
        2 -> Tone.of(ICON_AUDIO)
        3 -> Tone.of(ICON_DOCUMENT)
        4 -> Tone.of(ICON_APK)
        14 -> Tone.of(ICON_PDF)
        15 -> Tone.of(ICON_SHEET)
        else -> null
    }

    private fun chip(bit: Int, label: Int) = TextView(context).apply {
        setText(label)
        textSize = Style.SECONDARY
        typeface = Style.BOLD
        gravity = Gravity.CENTER
        // The shape, 12dp less, grows with its words.
        minHeight = maxOf(context.dp(Space.TOUCH), paint.fontSpacing.toInt() + context.dp(CHIP_ROOM))
        minWidth = context.dp(Space.TOUCH)
        setOnClickListener { onToggle(bit) }
        val lean = context.dp(Style.CHIP_CUT).toFloat()
        foreground = context.pressSlant(lean, lean, context.dp(Style.CHIP_INSET))
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.ToggleButton"
                info.isSelected = on and (1 shl bit) != 0
            }
        }
    }

    /**
     * Off, a kind of file is its colour on the panel. On, it is filled with it, and TalkBack says
     * it is selected. The label stays where it is.
     */
    private fun paint(chip: TextView, bit: Int, checked: Boolean) {
        val tone = toneOf(bit)
        @ColorRes val ink = if (checked) tone?.on ?: R.color.on_strong else tone?.mark ?: R.color.ink
        @ColorRes val fill = if (checked) tone?.fill ?: R.color.strong else R.color.panel
        chip.setTextColor(context.getColor(ink))
        val cut = context.dp(Style.CHIP_CUT).toFloat()
        // 36dp to see, in a 48dp target.
        chip.background = Slant(context.getColor(fill), cut, cut, context.dp(Style.CHIP_INSET))
        // After the background, whose own padding would replace it.
        chip.setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
    }
}
