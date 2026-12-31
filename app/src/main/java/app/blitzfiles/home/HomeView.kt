package app.blitzfiles.home

import app.blitzfiles.design.style
import app.blitzfiles.design.TextStyle
import app.blitzfiles.view.Box as ScreenBox
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.blitzfiles.R
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_ARCHIVE
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_FILE
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.keyOf
import app.blitzfiles.core.markText
import app.blitzfiles.core.originName
import app.blitzfiles.design.Fonts
import app.blitzfiles.design.Frame
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.Space
import app.blitzfiles.design.Style
import app.blitzfiles.design.TapView
import app.blitzfiles.design.TextInk
import app.blitzfiles.design.Tone
import app.blitzfiles.design.dp
import app.blitzfiles.design.icon
import app.blitzfiles.design.pressShape
import app.blitzfiles.design.pressTint
import app.blitzfiles.design.spPx
import app.blitzfiles.design.tintedIcon
import app.blitzfiles.design.windowWidth
import app.blitzfiles.favourites.Favourite
import app.blitzfiles.favourites.FavouritesRow
import app.blitzfiles.design.cutChipHeight
import app.blitzfiles.collections.CollectionsRow
import app.blitzfiles.collections.HomeCollection
import app.blitzfiles.collections.Suggestion
import app.blitzfiles.collections.SuggestionsRow
import app.blitzfiles.ops.textButton
import app.blitzfiles.preview.PlayMark
import app.blitzfiles.preview.PictureHolder
import app.blitzfiles.preview.Thumbnails
import kotlin.math.ceil

/** A recent card before it is sized, and the corner cut from one with no picture, dp. */
private const val CARD_WIDE = 100
private const val CARD_PICTURE = 92
private const val CARD_CUT_WIDE = 14
private const val CARD_CUT_HIGH = 56
/** What the words under a picture are taken to need before there is a card to ask, dp. */
private const val CARD_TEXT = 35
/** A type button's mark: the least and most room for it, its icon, and clear of the cut, dp. */
private const val MARK_LEAST = 22
private const val MARK_MOST = 28
private const val TYPE_ICON = 26
private const val MARK_CLEAR = 28
/** A place's rule, icon and the room over and under its name together, dp. */
private const val PLACE_RULE = 2
private const val PLACE_ICON = 22
private const val PLACE_ROOM = 16
private const val SEE_ALL_WIDE = 72
/** Between the two places that share a row, dp. */
private const val TYPE_GAP = 4

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private fun Context.textPaint(sp: Float, @ColorRes color: Int, face: Typeface? = null) =
    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        this.color = getColor(color)
        typeface = face
        fontFeatureSettings = "tnum"
    }

private val Paint.line get() = ceil(descent() - ascent()).toInt()

private fun TextPaint.fit(text: String, wide: Int) =
    TextUtils.ellipsize(text, this, wide.toFloat(), TextUtils.TruncateAt.END).toString()

/** The tag of a heading, for the layout audit. */
const val HEADING = "heading"

/** A box with its top right corner cut: [aside] pixels in, down to [down]. */
private fun Path.cornered(wide: Float, tall: Float, aside: Float, down: Float) {
    rewind()
    moveTo(0f, 0f)
    lineTo(wide - aside, 0f)
    lineTo(wide, minOf(down, tall))
    lineTo(wide, tall)
    lineTo(0f, tall)
    close()
}

/** A place beside the file types: [place] is listed, or without one [open] is called. */
class HomePlace(
    @param:DrawableRes val icon: Int, val label: String, val place: ByteArray? = null,
    val id: Int = View.NO_ID, val open: () -> Unit = {},
    /** A second line, such as a card's free space. */
    val detail: String = "",
)

/** Whether the last two of [places], the bin and Free up space, share a row. */
private fun paired(places: List<HomePlace>) = places.lastOrNull()?.id == R.id.home_free_up

/** A recent file: its picture or extension, its name, and where it came from. */
@SuppressLint("ViewConstructor")
private class RecentThumb(
    context: Context, private val names: Array<String>, private val root: String,
) : TapView(context), PictureHolder {
    var path = ""
        private set
    private var kind = ICON_FILE
    private var thumb: Thumbnails.Thumb? = null
    override val held get() = thumb
    private var request: Thumbnails.Want? = null
    private val name = context.textPaint(Style.SMALL, R.color.ink, Style.MEDIUM)
    private val from = context.textPaint(Style.TINY, R.color.tile_count)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private var wide = context.dp(CARD_WIDE)
    private var picture = context.dp(CARD_PICTURE)
    private var shortName = ""
    private var source = ""
    private var mark: String? = null

    init {
        isLongClickable = true
        // With no picture, the card has its corner cut.
        foreground = context.pressShape { w, h ->
            val cut = thumb == null
            cornered(w, h, if (cut) context.dp(CARD_CUT_WIDE).toFloat() else 0f,
                if (cut) minOf(context.dp(CARD_CUT_HIGH), picture * 7 / 10).toFloat() else 0f)
        }
    }

    private val pictured get() = kind == ICON_IMAGE || kind == ICON_VIDEO || kind == ICON_PDF

    /** The card's width and its picture's height, pixels. */
    fun size(width: Int, height: Int) {
        if (width == wide && height == picture) return
        wide = width
        picture = height
        cancel()
        thumb = null
        words()
        requestLayout()
    }

    private fun words() {
        val full = path.substringAfterLast('/')
        shortName = TextUtils.ellipsize(
            full, name, wide.toFloat(), TextUtils.TruncateAt.MIDDLE).toString()
        // A path's two ends say the most.
        source = TextUtils.ellipsize(context.originName(path, root), from, wide.toFloat(),
            TextUtils.TruncateAt.MIDDLE).toString()
    }

    fun show(next: String) {
        if (next == path) return
        cancel()
        path = next
        val full = next.substringAfterLast('/')
        kind = iconFor(full)
        mark = markText(full)
        thumb = if (pictured) Thumbnails.cached(next, -1, wide, picture)
            ?.takeIf { it.bitmap != null } else null
        words()
        contentDescription =
            full + ", " + names[kind] + ", " + context.originName(next, root)
        invalidate()
    }

    fun pictureBox(): ScreenBox {
        val at = IntArray(2)
        getLocationInWindow(at)
        return ScreenBox(at[0].toFloat(), at[1].toFloat(), wide.toFloat(), picture.toFloat())
    }

    fun requestThumbnail() {
        if (!pictured || thumb?.soft == false || request != null || path.isEmpty()) return
        val wanted = path
        val known = Thumbnails.cached(wanted, -1, wide, picture)
        if (known?.soft == false) {
            thumb = known.takeIf { it.bitmap != null }
            invalidate()
            return
        }
        request = Thumbnails.load(wanted, kind == ICON_VIDEO, wide, picture) {
            if (path == wanted) {
                // Held until the sharp one, so that it can still be cancelled.
                if (!it.soft) request = null
                thumb = it.takeIf { made -> made.bitmap != null }
                invalidate()
            }
        }
    }

    fun cancel() {
        request?.let(Thumbnails::cancel)
        request = null
    }

    /** What is under the picture. */
    val textTall get() = context.dp(Space.TIGHT) + name.line + from.line

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(wide, picture + textTall)

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val shown = thumb
        val bitmap = shown?.bitmap
        if (bitmap != null) {
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            if (shown.video) PlayMark.draw(canvas, 0f, 0f, bitmap.width, bitmap.height)
        } else {
            fill.color = context.getColor(R.color.tile)
            shape.cornered(wide.toFloat(), picture.toFloat(), context.dp(CARD_CUT_WIDE).toFloat(),
                minOf(context.dp(CARD_CUT_HIGH), picture * 7 / 10).toFloat())
            canvas.drawPath(shape, fill)
            val tone = context.getColor(Tone.of(kind).mark)
            val text = mark
            if (text == null) {
                val side = context.dp(Style.ICON)
                val left = context.dp(Space.SMALL)
                context.icon(R.drawable.ic_document, Tone.of(kind).mark).apply {
                    setBounds(left, picture - side - context.dp(Space.SMALL), left + side,
                        picture - context.dp(Space.SMALL))
                }.draw(canvas)
            } else {
                fill.color = tone
                fill.typeface = Fonts.face(context, text)
                fill.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                    Style.AREA_MARK, resources.displayMetrics)
                canvas.drawText(text, context.dp(Space.SMALL).toFloat(),
                    (picture - context.dp(Space.SMALL)).toFloat(), fill)
            }
        }
        var y = picture + context.dp(Space.TIGHT) - name.ascent()
        canvas.drawText(shortName, 0f, y, name)
        y += name.descent() - from.ascent()
        canvas.drawText(source, 0f, y, from)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.open)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(R.string.select)))
    }
}

/** A way in to a kind of file: its mark, name and count. Always in the same place. */
@SuppressLint("ViewConstructor")
private class TypeButton(
    context: Context, private val label: String, private val kind: Int,
    /** A drawable, or zero for the letters [mark]. */
    @DrawableRes iconId: Int, private val mark: String = "",
) : TapView(context) {
    @ColorRes
    private val tone = if (kind < 0) R.color.ink else Tone.of(kind).mark
    private val icon = if (iconId == 0) null else context.icon(iconId, tone)
    private val letters = context.textPaint(Style.MARK_HOME, tone)
    private val name = context.textPaint(Style.SMALL, R.color.tile_text, Style.BOLD)
    private val count = context.textPaint(Style.TINY, R.color.ink_soft)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.tile)
    }
    private val shape = Path()
    private var number = ""
    /** The name's size, one for all the types: that of the one with the least room. */
    var nameSize = 0f
        set(value) {
            if (value != field) invalidate()
            field = value
        }
    /** At least this high, pixels. */
    var least = 0

    init {
        contentDescription = label
        foreground = context.pressShape { w, h ->
            cornered(w, h, context.dp(Style.CORNER).toFloat(),
                context.dp(Style.CORNER_HIGH).toFloat())
        }
    }

    /** The size at which the name fits a button [wide] pixels wide. */
    fun fittingSize(wide: Int): Float {
        val full = context.spPx(Style.SMALL)
        name.textSize = full
        val room = wide - context.dp(Space.EDGE)
        val taken = name.measureText(label)
        return if (taken > room) maxOf(full * 3 / 4, full * room / taken) else full
    }

    fun show(items: Int) {
        val next = "%,d".format(items)
        if (next == number) return
        number = next
        contentDescription = context.getString(R.string.type_count, label,
            resources.getQuantityString(R.plurals.items, items, items))
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
            maxOf(least, context.dp(MARK_LEAST) + name.line + count.line + context.dp(Space.MID)))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = shape.cornered(
        w.toFloat(), h.toFloat(), context.dp(Style.CORNER).toFloat(),
        context.dp(Style.CORNER_HIGH).toFloat())

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, fill)
        // A low tile gives its mark less room, so that the count keeps clear of the foot.
        val lines = name.line + count.line
        val box = (height - lines - context.dp(Space.MID))
            .coerceIn(context.dp(MARK_LEAST), context.dp(MARK_MOST))
        var top = (height - box - lines) / 2
        val middle = width / 2f
        if (icon != null) {
            val side = minOf(context.dp(TYPE_ICON), box)
            val left = (width - side) / 2
            val up = top + (box - side) / 2
            icon.setBounds(left, up, left + side, up + side)
            icon.draw(canvas)
        } else {
            letters.typeface = Fonts.face(context, mark)
            letters.textAlign = Paint.Align.CENTER
            // Clear of the cut corner.
            val largest = context.spPx(Style.MARK_HOME)
            letters.textSize = largest
            val across = width - context.dp(MARK_CLEAR)
            val taken = letters.measureText(mark)
            if (taken > across) letters.textSize = largest * across / taken
            canvas.drawText(mark, middle,
                top + box / 2f - (letters.ascent() + letters.descent()) / 2, letters)
        }
        top += box
        name.textSize = nameSize
        val shown = name.fit(label, width - context.dp(Space.TIGHT))
        canvas.drawText(shown, middle - name.measureText(shown) / 2, top - name.ascent(), name)
        top += name.line
        canvas.drawText(number, middle - count.measureText(number) / 2, top - count.ascent(), count)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/**
 * Internal storage, the recycle bin and the like: an icon and a name in a ruled box. [part] is 0
 * or 1 for the halves of a row that two share, whose edges meet on the slant, else -1.
 */
@SuppressLint("ViewConstructor")
private class Place(
    context: Context, @DrawableRes iconId: Int, private val label: String,
    private val detail: String,
    private val part: Int,
) : TapView(context) {
    private val icon = context.tintedIcon(iconId)
    private val name = context.textPaint(Style.SECONDARY, R.color.ink, Style.BOLD)
    private val second = context.textPaint(Style.TINY, R.color.ink_soft)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.place_fill)
    }
    private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.place_line)
        style = Paint.Style.STROKE
        strokeWidth = context.dp(PLACE_RULE).toFloat()
    }
    private val face = Path()
    private val ruled = Path()
    var least = 0
    /** The label in one line or, where that doesn't fit, two. */
    private var lines = listOf(label)
    private var shortDetail = detail

    init {
        contentDescription = if (detail.isEmpty()) label else "$label, $detail"
        foreground = if (part < 0) context.pressTint()
            else context.pressShape { w, h -> trace(this, w, h, 0f) }
    }

    /** The box's outline, [inset] inside what is filled. */
    private fun trace(path: Path, w: Float, h: Float, inset: Float) {
        path.rewind()
        val x = if (part < 0) floatArrayOf(0f, w, w, 0f)
            else Frame.partShape(part, 2, w, h, context.dp(TYPE_GAP).toFloat())
        path.moveTo(x[0] + inset, inset)
        path.lineTo(x[1] - inset, inset)
        path.lineTo(x[2] - inset, h - inset)
        path.lineTo(x[3] + inset, h - inset)
        path.close()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        trace(face, w.toFloat(), h.toFloat(), 0f)
        trace(ruled, w.toFloat(), h.toFloat(), rule.strokeWidth / 2)
    }

    /** Fits the words into a box [wide] pixels wide, breaking the label before shrinking it. */
    private fun words(wide: Int) {
        val room = wide - context.dp(PLACE_ICON) - context.dp(Space.SMALL) * 2
        val full = context.spPx(Style.SECONDARY)
        name.textSize = full
        lines = if (name.measureText(label) <= room) listOf(label) else label.indices
            .filter { label[it] == ' ' }
            .map { listOf(label.substring(0, it), label.substring(it + 1)) }
            .minByOrNull { two -> two.maxOf { name.measureText(it) } } ?: listOf(label)
        val widest = lines.maxOf { name.measureText(it) }
        if (widest > room) name.textSize = maxOf(full * 3 / 4, full * room / widest)
        lines = lines.map { name.fit(it, room) }
        shortDetail = if (detail.isEmpty()) "" else second.fit(detail, room)
    }

    private val pile get() = lines.size * name.line + if (detail.isEmpty()) 0 else second.line

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wide = MeasureSpec.getSize(widthMeasureSpec)
        words(wide)
        setMeasuredDimension(wide, maxOf(least, pile + context.dp(PLACE_ROOM)))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(face, fill)
        canvas.drawPath(ruled, rule)
        val side = context.dp(PLACE_ICON)
        val gap = context.dp(Space.SMALL)
        var across = if (shortDetail.isEmpty()) 0f else second.measureText(shortDetail)
        for (i in lines.indices) across = maxOf(across, name.measureText(lines[i]))
        val left = ((width - side - gap - across) / 2).toInt()
        val top = (height - side) / 2
        icon.setBounds(left, top, left + side, top + side)
        icon.draw(canvas)
        val x = (left + side + gap).toFloat()
        var y = (height - pile) / 2f - name.ascent()
        for (i in lines.indices) {
            canvas.drawText(lines[i], x, y, name)
            if (i < lines.lastIndex) y += name.line
        }
        if (shortDetail.isNotEmpty()) {
            canvas.drawText(shortDetail, x, y + name.descent() - second.ascent(), second)
        }
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/**
 * The first screen: the free bar and the map, recent files, any favourites, the file types and the places, all on it at
 * normal text. The gaps, the recent pictures and then the map give way where room is short. No number
 * changes a size; only an empty list of recent files does.
 */
class HomeView(
    private val activity: Activity,
    root: ByteArray,
    private val onOpenPlace: (place: ByteArray) -> Unit,
    private val onPress: (place: ByteArray) -> Unit,
    private val onPressAbort: () -> Unit,
    private val onOpenFile: (path: ByteArray) -> Unit,
    /** A recent card was held. */
    private val onSelect: (path: ByteArray) -> Unit,
    /** A favourite was pressed, or held. */
    private val onFavourite: (Favourite) -> Unit,
    private val onForget: (Favourite) -> Unit,
    /** The free space bar was pressed. */
    onFree: () -> Unit,
    shortcuts: List<HomePlace>,
    /** The area that isn't a list of files was pressed, with what it shows of itself. */
    private val onOther: (size: String) -> Unit,
    /** A collection was pressed, or held. */
    private val onCollection: (HomeCollection) -> Unit,
    private val onCollectionHeld: (HomeCollection) -> Unit,
    /** A suggested collection was pressed, or with null See all of them. */
    private val onSuggestion: (Suggestion?) -> Unit,
) {
    private val rootPath = String(root, Charsets.UTF_8)
    private val typeNames = activity.resources.getStringArray(R.array.type_names)
    private val downloadsPlace =
        root + "/${StorageFolders.DOWNLOAD}".toByteArray()

    /** Off until the first frame has been drawn. */
    private var thumbnails = false

    /** Opens what is pressed with a listing already on its way. */
    private fun <T : TapView> T.opening(place: ByteArray): T {
        setOnClickListener { onOpenPlace(place) }
        onDown = { onPress(place) }
        onAbort = onPressAbort
        return this
    }

    private var data: HomeData? = null
    private var hasRecent = true

    /** What an area lists, or null for the one that lists nothing. */
    private fun placeOf(area: Int): ByteArray? = when (area) {
        AREA_VIDEO -> Category.VIDEOS.place
        AREA_IMAGE -> Category.IMAGES.place
        AREA_OTHER -> Category.OTHER.place
        AREA_AUDIO -> Category.AUDIO.place
        AREA_DOCUMENT -> Category.DOCUMENTS.place
        else -> null
    }

    private val name = Wordmark(activity)

    private val free = FreeBar(activity).apply { setOnClickListener { onFree() } }

    private val map = MapView(activity,
        onOpen = { area ->
            val place = placeOf(area)
            if (place != null) onOpenPlace(place)
            else onOther(data?.let {
                Formatter.formatShortFileSize(activity, MapModel.bytes(it)[AREA_SYSTEM])
            } ?: "")
        },
        onPress = { area -> placeOf(area)?.let(onPress) },
        onAbort = onPressAbort,
    )

    private fun heading(@StringRes label: Int) = TextView(activity).apply {
        setText(label)
        style(TextStyle.HOME_HEADING)
        isAccessibilityHeading = true
        tag = HEADING
        setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), 0)
    }

    private val recentHead = heading(R.string.recent)

    /** Its target reaches over the gaps above and below the heading it shares a line with. */
    private fun seeAllOf(open: () -> Unit) =
        activity.textButton(activity.getString(R.string.see_all), onClick = open).apply {
            setTextColor(activity.getColor(R.color.strong))
            minWidth = activity.dp(SEE_ALL_WIDE)
            // Ahead of what it reaches over.
            translationZ = 1f
        }

    private val seeAll = seeAllOf { onOpenPlace(Category.RECENT.place) }

    private val collectionsHead = heading(R.string.collections)
    private val seeCollections = seeAllOf { onOpenPlace(Category.COLLECTION.place) }.apply {
        contentDescription = activity.getString(R.string.see_all_collections)
    }

    private val suggestionsHead = heading(R.string.suggested)
    private val seeSuggestions = seeAllOf { onSuggestion(null) }.apply {
        contentDescription = activity.getString(R.string.see_all_suggestions)
    }
    private val suggestions = SuggestionsRow(activity, onSuggestion)

    private val recent = SidewaysRow(activity).apply {
        id = R.id.home_recent
        contentDescription = activity.getString(R.string.recent)
    }
    private val strip = recent.row

    private val typesHead = heading(R.string.file_types)

    private fun type(
        @StringRes label: Int, kind: Int, @DrawableRes icon: Int, place: ByteArray, mark: String = "") =
        TypeButton(activity, activity.getString(label), kind, icon, mark).opening(place)

    /** In the order of [HomeData.counts]. */
    private val types = listOf(
        type(R.string.images, ICON_IMAGE, R.drawable.ic_image, Category.IMAGES.place),
        type(R.string.videos, ICON_VIDEO, R.drawable.ic_video, Category.VIDEOS.place),
        type(R.string.documents, ICON_DOCUMENT, R.drawable.ic_document, Category.DOCUMENTS.place),
        type(R.string.pdfs, ICON_PDF, 0, Category.PDFS.place, "PDF"),
        type(R.string.audio, ICON_AUDIO, R.drawable.ic_audio, Category.AUDIO.place),
        type(R.string.downloads, -1, R.drawable.ic_download, downloadsPlace)
            .apply { id = R.id.home_downloads },
        type(R.string.apk_files, ICON_APK, 0, Category.APPS.place, "APK"),
        type(R.string.archives, ICON_ARCHIVE, 0, Category.ARCHIVE_FILES.place, "ZIP"),
    )

    private var places = emptyList<Place>()
    private var shownPlaces = ""
    private var shownShortcuts = emptyList<HomePlace>()

    private val collections = CollectionsRow(activity, onCollection, onCollectionHeld)
    /** Room is kept for the row of collections. */
    private var collected = false
    private val favouritesHead = heading(R.string.favourites)
    private val favourites = FavouritesRow(activity, onFavourite, onForget,
        { onPress(it.path) }, onPressAbort)

    /** Places everything for the size of the screen and of its text. */
    private inner class Body : ViewGroup(activity) {
        init {
            // A half's slanted edge reaches a little outside its own box.
            clipChildren = false
        }

        /** The height on screen, which the content should fit. */
        var viewport = 0
        private val rects = HashMap<View, IntArray>()

        private fun dp(value: Int) = context.dp(value)

        private fun put(view: View, left: Int, top: Int, width: Int, height: Int? = null): Int {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                if (height == null) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                else MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            val tall = if (view.visibility == GONE) 0 else view.measuredHeight
            rects.getOrPut(view) { IntArray(4) }.let {
                it[0] = left
                it[1] = top
                it[2] = left + width
                it[3] = top + tall
            }
            return top + tall
        }

        private fun cards(width: Int, picture: Int) {
            for (i in 0 until strip.childCount) {
                (strip.getChildAt(i) as RecentThumb).size(width, picture)
            }
        }

        /** How high [view] would be, [width] wide if that matters to it. */
        private fun tall(view: View, width: Int = 0): Int {
            view.measure(MeasureSpec.makeMeasureSpec(width,
                if (width > 0) MeasureSpec.EXACTLY else MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            return view.measuredHeight
        }

        private val growth by lazy(LazyThreadSafetyMode.NONE) {
            MapModel.growth(TextInk(activity)).toInt()
        }

        private val measures = object : HomeMeasure {
            override fun name(width: Int) = tall(name, width)

            override fun bar(width: Int, folded: Boolean): Int {
                free.folded = folded
                return tall(free, width)
            }

            private fun beside(head: TextView, button: View): Heading {
                val ink = ink(head)
                tall(button)
                // From the baseline both share.
                val over = button.baseline + ink.top
                return Heading(ink.height(), maxOf(0, over),
                    maxOf(0, button.measuredHeight - button.baseline - ink.bottom))
            }

            override fun recentHead() = beside(recentHead, seeAll)

            override fun collectionsHead() = beside(collectionsHead, seeCollections)

            override fun collection() = activity.cutChipHeight()

            override fun suggestionsHead() = beside(suggestionsHead, seeSuggestions)

            override fun cardText(): Int {
                val card = strip.getChildAt(0) as RecentThumb? ?: return dp(CARD_TEXT)
                return card.textTall
            }

            override fun typesHead() = Heading(ink(typesHead).height())

            override fun mapGrowth() = dp(growth)

            override fun type(width: Int, least: Int): Int {
                types.forEach { it.least = least }
                return types.maxOf { tall(it, width) }
            }

            override fun place(width: Int, least: Int): Int {
                places.forEach { it.least = least }
                return places.maxOf { tall(it, width) }
            }

            override fun favouritesHead() = Heading(ink(favouritesHead).height())

            override fun favourite() = tall(favourites.view)
        }

        /** The bounds of a heading's word, about its baseline. */
        private fun ink(view: TextView) = Rect().also {
            val word = view.text.toString()
            view.paint.getTextBounds(word, 0, word.length, it)
        }

        /** Puts a heading so that its word's ink starts at [box]'s top; returns its baseline. */
        private fun putHeading(view: TextView, box: Box?, taken: Int = 0): Int {
            view.visibility = if (box == null) GONE else VISIBLE
            if (box == null) return 0
            val wide = box.width - taken
            tall(view, wide)
            val baseline = box.top - ink(view).top
            val top = baseline - view.baseline
            rects.getOrPut(view) { IntArray(4) }.let {
                it[0] = box.left
                it[1] = top
                it[2] = box.left + wide
                it[3] = top + view.measuredHeight
            }
            return baseline
        }

        /** A heading and what is pressed at its right, on one baseline. */
        private fun putBeside(view: TextView, button: View, head: Box?) {
            button.visibility = if (head == null) GONE else VISIBLE
            if (head == null) {
                putHeading(view, null)
                return
            }
            tall(button)
            val wide = button.measuredWidth
            val top = putHeading(view, head, wide) - button.baseline
            put(button, Box(head.right - wide, top, head.right, top + button.measuredHeight))
        }

        /** Gives [view] its place, or hides it. */
        private fun put(view: View, box: Box?) {
            view.visibility = if (box == null) GONE else VISIBLE
            if (box == null) return
            view.measure(MeasureSpec.makeMeasureSpec(box.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(box.height, MeasureSpec.EXACTLY))
            rects.getOrPut(view) { IntArray(4) }.let {
                it[0] = box.left
                it[1] = box.top
                it[2] = box.right
                it[3] = box.bottom
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            // Whether there is anything recent is not the plan's to change.
            val hasRecent = hasRecent
            val plan = homePlan(width, viewport, resources.displayMetrics.density,
                resources.configuration.fontScale >= 1.5f, hasRecent, measures,
                !favourites.empty, places.size, collected, paired(shownShortcuts), !suggestions.empty)
            cards(plan.cardWidth, plan.picture)
            free.folded = plan.folded
            put(name, plan.title)
            put(free, plan.free)
            put(map, plan.map)
            putBeside(recentHead, seeAll, plan.recentHead)
            put(recent, plan.recent)
            putBeside(collectionsHead, seeCollections, plan.collectionsHead)
            put(collections.view, plan.collections)
            putBeside(suggestionsHead, seeSuggestions, plan.suggestionsHead)
            put(suggestions.view, plan.suggestions)
            putHeading(favouritesHead, plan.favouritesHead)
            put(favourites.view, plan.favourites)
            putHeading(typesHead, plan.typesHead)
            val size = types.minOf { it.fittingSize(plan.types[0].width) }
            types.forEach { it.nameSize = size }
            types.forEachIndexed { i, button -> put(button, plan.types[i]) }
            places.forEachIndexed { i, place -> put(place, plan.places[i]) }
            setMeasuredDimension(width, plan.bottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val at = rects[child] ?: continue
                if (child.visibility != GONE) child.layout(at[0], at[1], at[2], at[3])
            }
        }
    }

    private val body = Body().apply {
        // In the order TalkBack reads them.
        addView(name)
        addView(free)
        addView(map)
        addView(recentHead)
        addView(seeAll)
        addView(recent)
        addView(collectionsHead)
        addView(seeCollections)
        addView(collections.view)
        addView(suggestionsHead)
        addView(seeSuggestions)
        addView(suggestions.view)
        addView(favouritesHead)
        addView(favourites.view)
        addView(typesHead)
        types.forEach(::addView)
    }

    init {
        showPlaces(shortcuts)
    }

    val view: View = object : ScrollView(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            body.viewport = MeasureSpec.getSize(heightMeasureSpec)
            body.forceLayout()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        id = R.id.home
        addView(body)
    }

    /** Null leaves every number blank. */
    fun show(next: HomeData?) {
        data = next
        map.show(next)
        if (next == null) return
        free.show(next)
        // Until it is counted, Recent and the counts only keep their room.
        if (!next.counted) return
        types.forEachIndexed { i, button -> button.show(next.counts[i]) }
        showRecent(next.recent)
    }

    /** Replaces the places, if they differ: they stand last in [body]. */
    fun showPlaces(next: List<HomePlace>) {
        val key = next.joinToString("\n") { "${it.place?.let(::keyOf)} ${it.label} ${it.detail}" }
        if (key == shownPlaces) return
        shownPlaces = key
        places.forEach(body::removeView)
        shownShortcuts = next
        val pair = paired(next)
        places = next.mapIndexed { i, shortcut ->
            val part = if (pair) i - (next.size - 2) else -1
            Place(activity, shortcut.icon, shortcut.label, shortcut.detail, maxOf(-1, part)).apply {
                if (shortcut.id != View.NO_ID) id = shortcut.id
                val place = shortcut.place
                if (place != null) opening(place) else setOnClickListener { shortcut.open() }
            }
        }
        places.forEach(body::addView)
        body.requestLayout()
    }

    /** Keeps room for the collections, or gives it up. */
    fun reserveCollections(on: Boolean) {
        if (on == collected) return
        collected = on
        body.requestLayout()
    }

    /** Fills the room kept for the row, which moves nothing else. */
    fun showCollections(shown: List<HomeCollection>) = collections.show(shown)

    /** As home comes on screen, or after an answer of the user's: never by itself. */
    fun showSuggestions(shown: List<Suggestion>) {
        if (suggestions.show(shown)) body.requestLayout()
    }

    fun showFavourites(shown: List<Favourite>) {
        if (favourites.show(shown)) body.requestLayout()
    }

    private var recentPaths = emptyList<String>()

    /** Takes off the cards of files that have left their place, ahead of the next count. */
    fun forget(keys: Set<String>) {
        val kept = recentPaths.filter { keyOf(it.toByteArray()) !in keys }
        if (kept.size < recentPaths.size) showRecent(kept)
    }

    fun recent() = recentPaths

    private fun card(path: String) = (0 until strip.childCount)
        .map { strip.getChildAt(it) as RecentThumb }.firstOrNull { it.path == path }

    /** Where [path]'s recent card has its picture, in window pixels. */
    fun cardBox(path: String): ScreenBox? = card(path)?.pictureBox()

    /** Scrolls the recent cards so that [path]'s is in sight. */
    fun reveal(path: String) {
        val card = card(path) ?: return
        card.requestRectangleOnScreen(Rect(0, 0, card.width, card.height), true)
    }

    private fun showRecent(all: List<String>) {
        recentPaths = all
        // The first frame has only the cards that can be seen in it; the rest follow it.
        val paths = if (thumbnails) all
            else all.take(activity.windowWidth() / activity.dp(NARROW_CARD) + 2)
        // Known to be empty, it takes no room. Until it is known, its place is kept.
        hasRecent = paths.isNotEmpty()
        body.requestLayout()
        while (strip.childCount > paths.size) strip.removeViewAt(strip.childCount - 1)
        paths.forEachIndexed { i, path ->
            val thumb = strip.getChildAt(i) as RecentThumb?
                ?: RecentThumb(activity, typeNames, rootPath).also { added ->
                    // The file under the finger when it went down, though a newer one may
                    // have taken its place since.
                    var pressed = ""
                    added.onDown = { pressed = added.path }
                    fun target() = (if (added.fromTouch) pressed else added.path).toByteArray()
                    added.setOnClickListener { onOpenFile(target()) }
                    added.setOnLongClickListener {
                        // The finger may move on: it is not to scroll what is under it.
                        added.parent.requestDisallowInterceptTouchEvent(true)
                        onSelect(target())
                        true
                    }
                    strip.addView(added, LinearLayout.LayoutParams(WRAP, WRAP).apply {
                        marginEnd = activity.dp(Space.SMALL)
                    })
                }
            thumb.show(path)
            if (thumbnails) thumb.requestThumbnail()
        }
        if (thumbnails) body.post { loadThumbnails() }
    }

    fun loadThumbnails() {
        thumbnails = true
        if (strip.childCount < recentPaths.size) showRecent(recentPaths)
        for (i in 0 until strip.childCount) (strip.getChildAt(i) as RecentThumb).requestThumbnail()
    }
}
