package app.blitzfiles.browse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.cleanup.copiesHeading
import app.blitzfiles.core.Dates
import app.blitzfiles.core.Listing
import app.blitzfiles.design.CHIP_GAP
import app.blitzfiles.design.CHIP_PAD
import app.blitzfiles.design.RADIO_ROLE
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.filterChip
import app.blitzfiles.design.paintChip
import app.blitzfiles.home.Category
import app.blitzfiles.search.Kind
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The chips of the full list, in order. Those of one kind of file have its colour. */
internal val RECENT_CHIPS = listOf(
    Triple(Category.RECENT, R.string.all, null),
    Triple(Category.RECENT_DOWNLOADS, R.string.downloads, null),
    Triple(Category.RECENT_IMAGES, R.string.images, Kind.IMAGES),
    Triple(Category.RECENT_DOCUMENTS, R.string.documents, Kind.DOCUMENTS),
    Triple(Category.RECENT_VIDEOS, R.string.videos, Kind.VIDEOS),
)

/** The chips of the full list of recent files: one is on. */
class RecentChips(private val context: Context, private val onPick: (Category) -> Unit) {
    val view = SidewaysRow(context, end = Space.SMALL)

    private var on = Category.RECENT

    private val chips = RECENT_CHIPS.map { (category, label, kind) ->
        val chip = filterChip(context, RADIO_ROLE) { if (category != on) onPick(category) }
        chip.setText(label)
        view.addChip(chip, CHIP_GAP)
        Triple(category, chip, kind?.icon)
    }

    fun show(category: Category) {
        on = category
        for ((of, chip, icon) in chips) {
            paintChip(chip, icon, of == category, context.dp(CHIP_PAD))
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
