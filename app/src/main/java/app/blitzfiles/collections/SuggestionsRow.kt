package app.blitzfiles.collections

import android.content.Context
import app.blitzfiles.R
import app.blitzfiles.design.CutChip
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.icon
import java.text.NumberFormat

/** The longest a suggestion's name is before its middle is left out, dp. */
private const val LONGEST_NAME = 160

/** Home's row of suggested collections. Each opens with its files, to accept or turn down. */
class SuggestionsRow(private val context: Context, private val onOpen: (Suggestion) -> Unit) {
    val view = SidewaysRow(context).apply {
        contentDescription = context.getString(R.string.suggested_collections)
    }

    var empty = true
        private set
    private var all = emptyList<Suggestion>()

    /** True if it differs from what it showed. */
    fun show(next: List<Suggestion>): Boolean {
        if (next.size == all.size && next.indices.all { next[it] === all[it] }) return false
        all = next
        empty = next.isEmpty()
        view.row.removeAllViews()
        for (suggestion in next) {
            val icon = when (suggestion.source) {
                Source.ADD -> R.drawable.ic_new_folder
                Source.SERIES -> R.drawable.ic_collection
                Source.SEARCH -> R.drawable.ic_search
            }
            val name = context.titleOf(suggestion)
            val chip = CutChip(context, name,
                "  " + NumberFormat.getIntegerInstance().format(suggestion.files.size),
                LONGEST_NAME, context.getString(R.string.more)) { canvas, left, top, side ->
                context.icon(icon, R.color.ink_soft).apply {
                    setBounds(left, top, left + side, top + side)
                }.draw(canvas)
            }
            chip.contentDescription = name + ", " + context.resources.getQuantityString(
                R.plurals.items, suggestion.files.size, suggestion.files.size)
            chip.setOnClickListener { onOpen(suggestion) }
            chip.setOnLongClickListener {
                onOpen(suggestion)
                true
            }
            view.addChip(chip)
        }
        return true
    }
}
