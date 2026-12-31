package app.blitzfiles.apps

import android.app.Activity
import android.graphics.Insets
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.blitzfiles.R
import app.blitzfiles.browse.Empty
import app.blitzfiles.browse.EmptyState
import app.blitzfiles.browse.ScreenHeader
import app.blitzfiles.browse.Shape
import app.blitzfiles.design.CHIP_GAP
import app.blitzfiles.design.CHIP_PAD
import app.blitzfiles.design.RADIO_ROLE
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.filterChip
import app.blitzfiles.design.paintChip
import app.blitzfiles.design.slantFill
import app.blitzfiles.ops.Look
import app.blitzfiles.ops.textButton

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

private val NONE_UNUSED = Empty(R.string.no_unused_apps, R.string.no_unused_apps_line, Shape.SHEETS)
private val NO_ACCESS =
    Empty(R.string.usage_title, R.string.apps_need_access_line, Shape.SHEETS)

/** The screen's views: header, the periods, the list or what stands in for it, and the button. */
class AppsViews(
    private val activity: Activity,
    actions: AppActions,
    onPeriod: (Period) -> Unit,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onUninstall: () -> Unit,
) {
    private val header = ScreenHeader(activity).apply { title.id = View.NO_ID }
    private val selectAll = header.tool(R.drawable.ic_select_all, R.string.select_all, onSelectAll)

    init {
        header.clearTool(onClear)
    }

    private val chips = Period.entries.associateWith { period ->
        filterChip(activity, RADIO_ROLE) { onPeriod(period) }.apply { setText(period.label) }
    }
    private val periods = SidewaysRow(activity).apply {
        chips.values.forEach { addChip(it, CHIP_GAP) }
    }

    private val looking = TextView(activity).apply {
        textSize = Style.BODY
        setTextColor(activity.getColor(R.color.ink_soft))
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(activity.dp(Space.EDGE), activity.dp(Space.EDGE), activity.dp(Space.EDGE),
            activity.dp(Space.EDGE))
        setText(R.string.apps_looking)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val adapter = AppAdapter(actions)
    private val list = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        itemAnimator = null
        adapter = this@AppsViews.adapter
    }
    private val nothing = EmptyState(activity)
    private val uninstall = activity.textButton(
        activity.getString(R.string.uninstall), Look.DANGER, onUninstall).apply {
        slantFill(R.color.danger, Style.FIELD_CUT)
        setPadding(activity.dp(Space.EDGE * 2), activity.dp(Space.TIGHT),
            activity.dp(Space.EDGE * 2), activity.dp(Space.TIGHT))
    }

    val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(periods, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(looking, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
        addView(nothing, LinearLayout.LayoutParams(MATCH, 0, 1f))
        addView(uninstall, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = activity.dp(Space.SMALL)
            bottomMargin = activity.dp(Space.SMALL)
        })
    }

    /** What sheets are laid over. */
    val root = FrameLayout(activity).apply {
        setBackgroundColor(activity.getColor(R.color.background))
        addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    fun inset(bars: Insets) {
        // Lists grow no wider than the rest of the app's.
        val side = activity.dp(Space.side(activity.resources.configuration.screenWidthDp))
        column.setPadding(bars.left + side, bars.top, bars.right + side, bars.bottom)
    }

    private fun only(shown: View?, chosen: Int) {
        for (view in listOf(looking, list, nothing)) {
            view.visibility = if (view === shown) View.VISIBLE else View.GONE
        }
        val selecting = chosen > 0
        uninstall.visibility = if (selecting) View.VISIBLE else View.GONE
        header.selected(chosen, R.string.unused_apps)
    }

    fun showLooking() {
        only(looking, 0)
        periods.visibility = View.GONE
        selectAll.visibility = View.GONE
        header.line.text = ""
    }

    fun showNoAccess(allow: () -> Unit) {
        only(nothing, 0)
        periods.visibility = View.GONE
        selectAll.visibility = View.GONE
        header.line.text = ""
        nothing.show(NO_ACCESS, R.string.usage_allow, allow)
    }

    fun showApps(split: Split, period: Period, chosen: Int, chosenBytes: Long) {
        val empty = split.unused.isEmpty() && split.unrecorded.isEmpty()
        only(if (empty) nothing else list, chosen)
        periods.visibility = View.VISIBLE
        for ((each, chip) in chips) {
            paintChip(chip, null, each == period, activity.dp(CHIP_PAD))
        }
        selectAll.visibility = if (split.unused.isEmpty()) View.GONE else View.VISIBLE
        fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)
        fun count(apps: Int) =
            activity.resources.getQuantityString(R.plurals.app_count, apps, apps)
        header.line.text = when {
            chosen > 0 -> size(chosenBytes)
            split.unused.isEmpty() -> ""
            else -> activity.getString(R.string.apps_total, count(split.unused.size),
                size(split.bytes))
        }
        if (empty) nothing.show(NONE_UNUSED)
        val lines = ArrayList<Line>()
        if (split.unused.isEmpty()) lines.add(Line.Words(R.string.no_unused_apps, false))
        split.unused.forEach { lines.add(Line.App(it)) }
        if (split.unrecorded.isNotEmpty()) {
            lines.add(Line.Words(R.string.no_record_of_use, true))
            lines.add(Line.Words(R.string.no_record_line, false))
            split.unrecorded.forEach { lines.add(Line.App(it)) }
        }
        adapter.lines = lines
    }

    /** Icons have arrived. */
    fun redraw() = adapter.notifyItemRangeChanged(0, adapter.itemCount)
}
