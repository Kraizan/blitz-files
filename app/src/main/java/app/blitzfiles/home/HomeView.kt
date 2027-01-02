package app.blitzfiles.home

import android.app.Activity
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.blitzfiles.R
import app.blitzfiles.collections.CollectionsRow
import app.blitzfiles.collections.HomeCollection
import app.blitzfiles.collections.Suggestion
import app.blitzfiles.collections.SuggestionsRow
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.keyOf
import app.blitzfiles.design.GroupCard
import app.blitzfiles.design.ListRow
import app.blitzfiles.design.MATCH
import app.blitzfiles.design.SectionHeader
import app.blitzfiles.design.SidewaysRow
import app.blitzfiles.design.Space
import app.blitzfiles.design.TapView
import app.blitzfiles.design.TextStyle
import app.blitzfiles.design.WRAP
import app.blitzfiles.design.dp
import app.blitzfiles.design.onFingerDown
import app.blitzfiles.design.style
import app.blitzfiles.design.textPaint
import app.blitzfiles.design.windowWidth
import app.blitzfiles.favourites.Favourite
import app.blitzfiles.favourites.FavouritesRow
import app.blitzfiles.view.Box as ScreenBox

/** A recent card: how many fit across, its least and most width and its picture's height, dp. */
private const val CARDS_ACROSS = 4
private const val CARD_LEAST = 76
private const val CARD_MOST = 112
private const val CARD_PICTURE = 72

/** The tag of a heading, for the layout audit. */
const val HEADING = "heading"

/** A place in the card at the foot: [place] is listed, or without one [open] is called. */
class HomePlace(
    @param:DrawableRes val icon: Int, val label: String, val place: ByteArray? = null,
    val id: Int = View.NO_ID, val open: () -> Unit = {},
    /** A second line, such as a card's free space. */
    val detail: String = "",
)

/**
 * The first screen: the storage, recent files, suggestions, collections, any favourites, the file
 * types and the places. It scrolls, moves nothing once drawn and animates nothing.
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
    /** The storage card was pressed. */
    onFree: () -> Unit,
    shortcuts: List<HomePlace>,
    /** Apps and system were pressed, with their size. */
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

    private val card = StorageCard(activity, onFree, onOpen = { onOpenPlace(it.place) },
        onPress = { onPress(it.place) }, onAbort = onPressAbort, onApps = onOther)

    private val name = TextView(activity).apply {
        setText(R.string.app_name)
        style(TextStyle.WORDMARK)
        isAccessibilityHeading = true
        gravity = Gravity.CENTER_VERTICAL
        minHeight = activity.dp(Space.TITLE)
        setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), 0)
    }

    private fun heading(@StringRes label: Int, seeAll: (() -> Unit)? = null, said: Int = 0) =
        SectionHeader(activity, activity.getString(label),
            if (seeAll == null) "" else activity.getString(R.string.see_all), seeAll ?: {}).apply {
            title.tag = HEADING
            if (said != 0) button?.contentDescription = activity.getString(said)
        }

    private val recent = SidewaysRow(activity).apply {
        id = R.id.home_recent
        contentDescription = activity.getString(R.string.recent)
    }
    private val strip = recent.row

    private val cardWidth = run {
        val gaps = activity.dp(Space.EDGE) * 2 + activity.dp(Space.SMALL) * (CARDS_ACROSS - 1)
        ((activity.windowWidth() - gaps) / CARDS_ACROSS)
            .coerceIn(activity.dp(CARD_LEAST), activity.dp(CARD_MOST))
    }

    private val suggestions = SuggestionsRow(activity, onSuggestion)
    private val collections = CollectionsRow(activity, onCollection, onCollectionHeld)
    private val favourites = FavouritesRow(activity, onFavourite, onForget,
        { onPress(it.path) }, onPressAbort)

    private fun type(
        @StringRes label: Int, @DrawableRes icon: Int, place: ByteArray, mark: String = "") =
        TypeButton(activity, activity.getString(label), icon, mark).opening(place)

    /** In the order of [HomeData.counts]. */
    private val types = listOf(
        type(R.string.images, R.drawable.ic_image, Category.IMAGES.place),
        type(R.string.videos, R.drawable.ic_video, Category.VIDEOS.place),
        type(R.string.documents, R.drawable.ic_document, Category.DOCUMENTS.place),
        type(R.string.pdfs, 0, Category.PDFS.place, "PDF"),
        type(R.string.audio, R.drawable.ic_audio, Category.AUDIO.place),
        type(R.string.downloads, R.drawable.ic_download, downloadsPlace)
            .apply { id = R.id.home_downloads },
        type(R.string.apk_files, 0, Category.APPS.place, "APK"),
        type(R.string.archives, 0, Category.ARCHIVE_FILES.place, "ZIP"),
    )

    /** A heading and what it heads, shown or gone together. */
    private fun section(head: SectionHeader, content: View) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, activity.dp(Space.SMALL), 0, 0)
        addView(head, MATCH, WRAP)
        addView(content, MATCH, WRAP)
    }

    private val recentSection = section(
        heading(R.string.recent, { onOpenPlace(Category.RECENT.place) }), recent)
    private val suggestionSection = section(heading(R.string.suggested, { onSuggestion(null) },
        R.string.see_all_suggestions), suggestions.view)
    private val collectionSection = section(heading(R.string.collections,
        { onOpenPlace(Category.COLLECTION.place) }, R.string.see_all_collections), collections.view)
    private val favouriteSection = section(heading(R.string.favourites), favourites.view)

    private val places = GroupCard(activity)
    private var shownPlaces = ""

    private fun LinearLayout.addCard(view: View, above: Int = 0) = addView(view,
        LinearLayout.LayoutParams(MATCH, WRAP).apply {
            marginStart = activity.dp(Space.EDGE)
            marginEnd = activity.dp(Space.EDGE)
            topMargin = activity.dp(above)
        })

    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(name, MATCH, WRAP)
        addCard(card)
        addView(recentSection, MATCH, WRAP)
        addView(suggestionSection, MATCH, WRAP)
        addView(collectionSection, MATCH, WRAP)
        addView(favouriteSection, MATCH, WRAP)
        addView(section(heading(R.string.file_types), FrameLayout(activity).apply {
            setPadding(activity.dp(Space.EDGE), 0, activity.dp(Space.EDGE), 0)
            addView(typeGrid(activity, types))
        }), MATCH, WRAP)
        addCard(places, Space.SECTION)
        setPadding(0, 0, 0, activity.dp(Space.EDGE))
    }

    init {
        showPlaces(shortcuts)
        suggestionSection.visibility = View.GONE
        collectionSection.visibility = View.GONE
        favouriteSection.visibility = View.GONE
        // Until it is known whether there is anything recent, its place is kept.
        strip.minimumHeight = activity.dp(CARD_PICTURE) +
            (activity.textPaint(TextStyle.LABEL).fontSpacing * 2).toInt() + activity.dp(Space.TIGHT)
    }

    val view: View = ScrollView(activity).apply {
        id = R.id.home
        isFillViewport = false
        addView(body)
    }

    /** Null leaves every number blank. */
    fun show(next: HomeData?) {
        card.show(next)
        // Until it is counted, Recent and the counts only keep their room.
        if (next == null || !next.counted) return
        types.forEachIndexed { i, button -> button.show(next.counts[i]) }
        showRecent(next.recent)
    }

    /** Replaces the places, if they differ. */
    fun showPlaces(next: List<HomePlace>) {
        val key = next.joinToString("\n") { "${it.place?.let(::keyOf)} ${it.label} ${it.detail}" }
        if (key == shownPlaces) return
        shownPlaces = key
        places.removeAllViews()
        for (shortcut in next) {
            val place = shortcut.place
            val row = ListRow(activity, shortcut.icon, shortcut.label, shortcut.detail) {
                if (place != null) onOpenPlace(place) else shortcut.open()
            }
            if (shortcut.id != View.NO_ID) row.id = shortcut.id
            // The listing starts as the finger goes down.
            if (place != null) row.onFingerDown(onPressAbort) { onPress(place) }
            places.addView(row, MATCH, WRAP)
        }
    }

    /** Keeps room for the collections, or gives it up. */
    fun reserveCollections(on: Boolean) {
        collectionSection.visibility = if (on) View.VISIBLE else View.GONE
        // As high as a chip will be, so that filling it moves nothing.
        val lines = activity.textPaint(TextStyle.VALUE_SMALL).fontSpacing +
            activity.textPaint(TextStyle.LABEL).fontSpacing
        collections.view.minimumHeight =
            maxOf(activity.dp(Space.ROW), lines.toInt() + activity.dp(Space.SMALL) * 2)
    }

    fun showCollections(shown: List<HomeCollection>) = collections.show(shown)

    /** As home comes on screen, or after an answer of the user's: never by itself. */
    fun showSuggestions(shown: List<Suggestion>) {
        suggestions.show(shown)
        suggestionSection.visibility = if (suggestions.empty) View.GONE else View.VISIBLE
    }

    fun showFavourites(shown: List<Favourite>) {
        favourites.show(shown)
        favouriteSection.visibility = if (favourites.empty) View.GONE else View.VISIBLE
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
            else all.take(activity.windowWidth() / activity.dp(CARD_LEAST) + 2)
        // Known to be empty, it takes no room. Until it is known, its place is kept.
        recentSection.visibility = if (paths.isEmpty()) View.GONE else View.VISIBLE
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
            thumb.size(cardWidth, activity.dp(CARD_PICTURE))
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
