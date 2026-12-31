package app.blitzfiles.search

import android.app.Activity
import android.app.DatePickerDialog
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.browse.BrowserViews
import app.blitzfiles.core.Bin
import app.blitzfiles.core.Dates
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.Volumes
import app.blitzfiles.core.Work
import app.blitzfiles.design.CHIP_PAD
import app.blitzfiles.design.Fill
import app.blitzfiles.design.Flow
import app.blitzfiles.design.Fonts
import app.blitzfiles.design.Frame
import app.blitzfiles.design.PartView
import app.blitzfiles.design.PartsRow
import app.blitzfiles.design.STICKY
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.dp
import app.blitzfiles.design.filterChip
import app.blitzfiles.design.gapUnder
import app.blitzfiles.design.paintChip
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.sheetText
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

private const val TITLE_SIZE = 20f
private const val TITLE_HIGH = 28f
/** More folders than this in one are not offered one by one. */
private const val MOST_FOLDERS = 500

/**
 * The sheet of all the filters. It changes a copy, which counts as it goes, and hands it back
 * only if the main button is pressed: any other way out leaves things as they were.
 */
class FilterPanel(
    private val activity: Activity,
    private val views: BrowserViews,
    private val root: ByteArray,
    private var draft: SearchFilters,
    /** The sources that exist, as [existingSources] gives them. */
    private val sources: Int,
    /** Counts what [SearchFilters] would show, and says so later. */
    private val count: (SearchFilters, (found: Int?, more: Boolean) -> Unit) -> Unit,
    /** The sheet has gone: with what to apply, or null. */
    private val done: (SearchFilters?) -> Unit,
) {
    private var chosen: SearchFilters? = null
    private val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    /** Repaint the chips after a change. */
    private val paints = ArrayList<() -> Unit>()
    private var show: PartView? = null

    fun open() {
        build()
        views.sheets.custom(activity.getString(R.string.filters), content) { done(chosen) }
    }

    /** Counts again, as after the index has changed. */
    fun recount() {
        val button = show ?: return
        val asked = draft
        count(asked) { found, more ->
            if (asked != draft || show !== button) return@count
            button.relabel(when {
                found == null -> activity.getString(R.string.show_files)
                more -> activity.getString(R.string.show_more_files, found)
                else -> activity.resources.getQuantityString(R.plurals.show_files_count, found, found)
            })
        }
    }

    private fun change(next: SearchFilters) {
        draft = next
        paints.forEach { it() }
        recount()
    }

    private fun put(view: View, above: Int = 0) =
        content.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = activity.dp(above) })

    private fun title(text: String) = activity.sheetText(
        text, TITLE_SIZE, TITLE_HIGH, face = Fonts.face(activity, text),
    ).apply { isAccessibilityHeading = true }

    private fun group(label: Int): Flow {
        put(activity.sheetText(activity.getString(label), Style.DETAIL, Style.DETAIL_LINE,
            R.color.ink_soft, Style.BOLD).apply {
            isAccessibilityHeading = true
            gapUnder(Space.TIGHT)
        }, Frame.LABEL_ABOVE)
        return Flow(activity, activity.dp(Space.TIGHT)).also { put(it) }
    }

    /** A chip that [on] says is on, and whose tap gives [next]. */
    private fun Flow.chip(
        label: String, icon: Int? = null, on: () -> Boolean, next: () -> Unit,
    ): TextView {
        val chip = filterChip(activity, onClick = next)
        chip.text = label
        val paint = { paintChip(chip, icon, on(), activity.dp(CHIP_PAD), R.color.well) }
        paint()
        paints.add(paint)
        addView(chip)
        return chip
    }

    private fun build() {
        content.removeAllViews()
        paints.clear()
        put(title(activity.getString(R.string.filters)))
        val types = group(R.string.filter_type)
        for (kind in Kind.entries) {
            types.chip(activity.getString(kind.label), kind.icon, { draft.has(kind) }) {
                change(draft.toggle(kind))
            }
        }
        dateGroup()
        sizeGroup()
        placeGroup()
        val orders = group(R.string.sort_results)
        for (order in ResultOrder.entries) {
            orders.chip(activity.getString(order.label), null, { draft.order == order }) {
                change(draft.copy(order = order))
            }
        }
        buttons(
            PartView(activity, activity.getString(R.string.clear_all), Fill.QUIET, null, Style.MARK) {
                draft = SearchFilters.NONE
                build()
            },
            PartView(activity, activity.getString(R.string.show_files), Fill.FILLED, null, Style.MARK) {
                chosen = draft
                views.hideSheet()
            }.also { show = it })
        recount()
    }

    /**
     * The gap over the buttons is part of what is held at the foot, so that nothing above ever
     * touches them. A chip has its own inset, which makes up the rest of the usual gap.
     */
    private fun buttons(vararg parts: PartView) = put(FrameLayout(activity).apply {
        tag = STICKY
        setBackgroundColor(activity.getColor(R.color.sheet))
        setPadding(0, activity.dp(Frame.TEXT_TO_BUTTONS - Style.CHIP_INSET), 0, 0)
        clipChildren = false
        clipToPadding = false
        addView(PartsRow(activity).apply { parts.forEach(::addView) })
    })

    private fun dateGroup() {
        val dates = group(R.string.filter_date)
        val custom = Flow(activity, activity.dp(Space.TIGHT))
        val days = Dates()
        fun words(label: Int, day: Long) = activity.getString(label,
            if (day == NO_DAY) activity.getString(R.string.any_date)
            else days.day(LocalDate.ofEpochDay(day).atStartOfDay(ZoneId.systemDefault()).toEpochSecond()))
        for (choice in DateChoice.entries) {
            dates.chip(activity.getString(choice.label), null, { draft.date == choice }) {
                if (draft.date != choice) change(draft.withDate(choice))
            }
        }
        val from = custom.chip("", null, { draft.fromDay != NO_DAY }) {
            pickDay(draft.fromDay) { change(draft.copy(fromDay = it)) }
        }
        val to = custom.chip("", null, { draft.toDay != NO_DAY }) {
            pickDay(draft.toDay) { change(draft.copy(toDay = it)) }
        }
        val paint = {
            custom.visibility = if (draft.date == DateChoice.CUSTOM) View.VISIBLE else View.GONE
            from.text = words(R.string.date_from, draft.fromDay)
            to.text = words(R.string.date_to, draft.toDay)
        }
        paint()
        paints.add(paint)
        put(custom)
    }

    private fun pickDay(now: Long, picked: (Long) -> Unit) {
        val day = if (now == NO_DAY) LocalDate.now() else LocalDate.ofEpochDay(now)
        DatePickerDialog(activity, R.style.DatePicker, { _, year, month, of ->
            picked(LocalDate.of(year, month + 1, of).toEpochDay())
        }, day.year, day.monthValue - 1, day.dayOfMonth).show()
    }

    private fun sizeGroup() {
        val sizes = group(R.string.filter_size)
        for (choice in SizeChoice.entries) {
            sizes.chip(activity.getString(choice.label), null, { draft.size == choice }) {
                if (draft.size != choice) change(draft.withSize(choice))
            }
        }
        val custom = LinearLayout(activity)
        fun field(hint: Int, now: Long, set: (Long) -> Unit) = EditText(activity).apply {
            setHint(hint)
            contentDescription = activity.getString(hint)
            textSize = Style.BODY
            setTextColor(activity.getColor(R.color.ink))
            setHintTextColor(activity.getColor(R.color.ink_soft))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (now > 0) setText(BigDecimal.valueOf(now).movePointLeft(6).stripTrailingZeros().toPlainString())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    set(((s.toString().toDoubleOrNull() ?: 0.0) * MEGABYTE).toLong())
                }
            })
            custom.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = activity.dp(Space.SMALL) })
        }
        field(R.string.size_from, draft.least) { change(draft.copy(least = it)) }
        field(R.string.size_to, draft.most) { change(draft.copy(most = it)) }
        val paint = {
            custom.visibility = if (draft.size == SizeChoice.CUSTOM) View.VISIBLE else View.GONE
        }
        paint()
        paints.add(paint)
        put(custom)
    }

    private fun placeGroup() {
        val places = group(R.string.filter_where)
        for (source in SourceFolder.entries) {
            if (sources and (1 shl source.ordinal) == 0) continue
            places.chip(activity.getString(source.label), null, { draft.has(source) }) {
                change(draft.toggle(source))
            }
        }
        for (volume in Volumes.list) {
            places.chip(volume.label, null, { volume.path in draft.volumes }) {
                change(draft.toggleVolume(volume.path))
            }
        }
        val folder = places.chip("", null, { draft.folder != null }) {
            if (draft.folder != null) change(draft.copy(folder = null))
            else browse(if (Volumes.list.isEmpty()) String(root, Charsets.UTF_8) else null)
        }
        val paint = {
            folder.text = draft.folder?.substringAfterLast('/')
                ?: activity.getString(R.string.choose_folder_filter)
        }
        paint()
        paints.add(paint)
    }

    /** The sheet shows the folders in [path], or with null the storages, to choose one. */
    private fun browse(path: String?) {
        val top = String(root, Charsets.UTF_8)
        if (path == null) {
            val storages = listOf(activity.getString(R.string.internal_storage) to top) +
                Volumes.list.map { it.label to it.path }
            return folders(activity.getString(R.string.choose_folder_filter), null, storages)
        }
        val hidden = Prefs.flags(activity)
        Work.stat.execute {
            val dir = path.toByteArray()
            val list = Bin.hide(root, dir, PackedList(NativeCore.listDir(dir, hidden)))
            val found = ArrayList<Pair<String, String>>()
            var i = 0
            while (i < list.count && found.size < MOST_FOLDERS) {
                if (list.type(i) == PackedList.DIRECTORY) {
                    val name = String(list.entry(i), Charsets.UTF_8)
                    // A name that isn't valid UTF-8 can't be kept as a String.
                    if (name.toByteArray().contentEquals(list.entry(i))) found.add(name to "$path/$name")
                }
                i++
            }
            Work.main.post {
                // Gone, or elsewhere by now.
                if (activity.isDestroyed || !content.isAttachedToWindow) return@post
                val volume = Volumes.list.firstOrNull { it.path == path }
                val name = volume?.label ?: if (path == top) activity.getString(R.string.internal_storage)
                    else path.substringAfterLast('/')
                folders(name, path, found)
            }
        }
    }

    private fun folders(name: String, path: String?, inside: List<Pair<String, String>>) {
        content.removeAllViews()
        paints.clear()
        show = null
        put(title(name))
        fun row(text: String, go: () -> Unit) = put(TextView(activity).apply {
            this.text = text
            textSize = Style.BODY
            setTextColor(activity.getColor(R.color.ink))
            gravity = Gravity.CENTER_VERTICAL
            minHeight = activity.dp(Space.TOUCH)
            setPadding(0, activity.dp(Space.SMALL), 0, activity.dp(Space.SMALL))
            foreground = activity.pressTint()
            isFocusable = true
            setOnClickListener { go() }
        })
        val top = path == String(root, Charsets.UTF_8) || Volumes.list.any { it.path == path }
        if (path != null && (!top || Volumes.list.isNotEmpty())) {
            row(activity.getString(R.string.up_one_folder)) {
                browse(if (top) null else path.substringBeforeLast('/'))
            }
        }
        inside.forEach { (label, to) -> row(label) { browse(to) } }
        val back = PartView(activity, activity.getString(R.string.cancel), Fill.QUIET, null, Style.MARK) {
            build()
        }
        if (path == null) {
            buttons(back)
        } else {
            buttons(back, PartView(activity, activity.getString(R.string.use_this_folder), Fill.FILLED,
                null, Style.MARK) {
                draft = draft.copy(folder = path)
                build()
            })
        }
    }
}
