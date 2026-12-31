package app.blitzfiles.groups

import android.content.Context
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import app.blitzfiles.R
import app.blitzfiles.design.CutChip
import app.blitzfiles.design.Space
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import java.text.NumberFormat

/** The longest a group's name is before its middle is left out, dp. */
private const val LONGEST_NAME = 160

/** Home's row of groups, scrolling sideways. Holding one gives what can be done with it. */
class GroupsRow(
    private val context: Context,
    private val onOpen: (HomeGroup) -> Unit,
    private val onHold: (HomeGroup) -> Unit,
) {
    private val row = LinearLayout(context).apply {
        setPadding(context.dp(Space.EDGE), 0, context.dp(Space.EDGE), 0)
    }

    val view = HorizontalScrollView(context).apply {
        contentDescription = context.getString(R.string.groups)
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
        addView(row)
    }

    private var all = emptyList<HomeGroup>()

    fun show(next: List<HomeGroup>) {
        if (next.size == all.size && next.indices.all {
                next[it].key == all[it].key && next[it].name == all[it].name &&
                    next[it].count == all[it].count
            }) return
        all = next
        row.removeAllViews()
        for (group in next) {
            val after = if (group.saved) ""
                else "  " + NumberFormat.getIntegerInstance().format(group.count)
            val id = if (group.saved) R.drawable.ic_search else R.drawable.ic_document
            val chip = CutChip(context, group.name, after, LONGEST_NAME,
                context.getString(R.string.more), low = true) { canvas, left, top, side ->
                context.icon(id, R.color.ink_soft).apply {
                    setBounds(left, top, left + side, top + side)
                }.draw(canvas)
            }
            chip.contentDescription = if (group.saved) {
                context.getString(R.string.saved_group, group.name)
            } else {
                context.resources.getQuantityString(
                    R.plurals.group_of_files, group.count, group.name, group.count)
            }
            chip.setOnClickListener { onOpen(group) }
            chip.setOnLongClickListener {
                onHold(group)
                true
            }
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = context.dp(Space.SMALL) })
        }
    }
}
