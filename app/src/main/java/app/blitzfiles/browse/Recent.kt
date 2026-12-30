package app.blitzfiles.browse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.cleanup.copiesHeading
import app.blitzfiles.core.Dates
import app.blitzfiles.core.Listing
import app.blitzfiles.design.Slant
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.pressSlant
import app.blitzfiles.home.Category
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private val CHIPS = listOf(
    Category.RECENT to R.string.all,
    Category.RECENT_DOWNLOADS to R.string.downloads,
    Category.RECENT_IMAGES to R.string.images,
    Category.RECENT_DOCUMENTS to R.string.documents,
    Category.RECENT_VIDEOS to R.string.videos,
)

/** The chips of the full list of recent files: one is on. */
class RecentChips(private val context: Context, private val onPick: (Category) -> Unit) {
    private val row = LinearLayout(context).apply {
        setPadding(context.dp(Space.EDGE), 0, context.dp(Space.SMALL), 0)
    }

    val view = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }

    private var on = Category.RECENT

    private val chips = CHIPS.map { (category, label) ->
        category to TextView(context).apply {
            setText(label)
            textSize = Style.SECONDARY
            typeface = Style.BOLD
            gravity = Gravity.CENTER
            minHeight = context.dp(Space.TOUCH)
            minWidth = context.dp(Space.TOUCH)
            setOnClickListener { if (category != on) onPick(category) }
            val lean = context.dp(Style.CHIP_CUT).toFloat()
            foreground = context.pressSlant(lean, lean, context.dp(Style.CHIP_INSET))
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View, info: AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.RadioButton"
                    info.isSelected = category == on
                }
            }
            row.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, context.dp(Space.TOUCH),
            ).apply { marginEnd = context.dp(Space.SMALL) })
        }
    }

    fun show(category: Category) {
        on = category
        for ((of, chip) in chips) {
            val checked = of == category
            @ColorRes val ink = if (checked) R.color.on_strong else R.color.ink
            chip.setTextColor(context.getColor(ink))
            val cut = context.dp(Style.CHIP_CUT).toFloat()
            chip.background = Slant(context.getColor(
                if (checked) R.color.strong else R.color.panel), cut, cut, context.dp(Style.CHIP_INSET))
            chip.setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
        }
    }
}

/** Heads each day of the list of recent files, above its first row. */
class DayHeaders(private val context: Context, private val listing: () -> Listing) :
    RecyclerView.ItemDecoration() {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, Style.DETAIL,
            context.resources.displayMetrics)
        typeface = Style.BOLD
        color = context.getColor(R.color.ink_soft)
    }
    private val dates = Dates()
    private val zone = ZoneId.systemDefault()

    private fun day(seconds: Long) =
        Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()

    private val high get() = (paint.fontSpacing + context.dp(Space.MID)).toInt()

    /** The heading over row [at], or null if it follows a row of the same day. */
    private fun heading(at: Int): String? {
        val shown = listing()
        if (shown.sets != null) {
            return if (shown.grid) null else copiesHeading(context, shown, at)
        }
        val added = shown.dates ?: return null
        if (shown.category?.recent != true || shown.grid) return null
        if (at < 0 || at >= shown.list.count) return null
        val day = day(added[at])
        if (at > 0 && day(added[at - 1]) == day) return null
        val today = LocalDate.now(zone)
        return when (day) {
            today -> context.getString(R.string.today)
            today.minusDays(1) -> context.getString(R.string.yesterday)
            else -> dates.day(added[at])
        }
    }

    override fun getItemOffsets(
        outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State,
    ) {
        val at = parent.getChildAdapterPosition(view)
        outRect.set(0, if (heading(at) == null) 0 else high, 0, 0)
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val text = heading(parent.getChildAdapterPosition(child)) ?: continue
            canvas.drawText(text, context.dp(Space.EDGE).toFloat(),
                child.top + child.translationY - context.dp(Space.TIGHT) - paint.descent(), paint)
        }
    }
}
