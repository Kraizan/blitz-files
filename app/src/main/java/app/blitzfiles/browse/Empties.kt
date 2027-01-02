package app.blitzfiles.browse

import app.blitzfiles.R
import app.blitzfiles.cleanup.CleanupStore
import app.blitzfiles.core.Listing
import app.blitzfiles.home.Category

private fun kind(headline: Int, glyph: Int, letters: String? = null) =
    Empty(headline, R.string.empty_type_line, Shape.SHEETS, glyph, letters)

/** What each empty place says and looks like, each made when first needed. */
object Empties {
    private val folder by lazy {
        Empty(R.string.empty_folder, R.string.empty_folder_line, Shape.FOLDER)
    }
    private val recent by lazy {
        Empty(R.string.empty_recent, R.string.empty_recent_line, Shape.SHEETS, R.drawable.ic_recent)
    }
    val bin by lazy {
        Empty(R.string.empty_deleted, R.string.empty_deleted_line, Shape.BIN)
    }
    val search by lazy { noMatch(R.string.no_match_line) }
    /** A search with filters on, which the screen then offers to clear. */
    val filtered by lazy { noMatch(R.string.no_match_filtered) }

    private fun noMatch(line: Int) = Empty(R.string.no_match, line, Shape.SEARCH)

    private val alike by lazy {
        Empty(R.string.alike_empty, R.string.alike_empty_line, Shape.SHEETS, R.drawable.ic_document)
    }

    /** For a folder's listing, a category's or a "More like this" list. */
    fun of(listing: Listing): Empty = when (listing.category) {
        null -> if (listing.alike != null) alike else folder
        Category.IMAGES -> kind(R.string.no_images, R.drawable.ic_image)
        Category.VIDEOS -> kind(R.string.no_videos, R.drawable.ic_play)
        Category.AUDIO -> kind(R.string.no_audio, R.drawable.ic_audio)
        Category.DOCUMENTS -> kind(R.string.no_documents, R.drawable.ic_document)
        Category.APPS -> kind(R.string.no_apks, 0, "APK")
        Category.PDFS -> kind(R.string.no_pdfs, 0, "PDF")
        Category.ARCHIVE_FILES -> kind(R.string.no_archives, 0, "ZIP")
        // A plain file.
        Category.OTHER -> kind(R.string.no_other_files, 0)
        Category.RECENT_DOWNLOADS -> downloads
        Category.RECENT, Category.RECENT_IMAGES, Category.RECENT_DOCUMENTS,
        Category.RECENT_VIDEOS -> recent
        Category.DUPLICATES, Category.LARGE_FILES, Category.OLD_DOWNLOADS,
        Category.SPARE_APKS, Category.OLD_FILES -> cleanup
        Category.COLLECTION -> collection
        Category.SIMILAR_PHOTOS -> if (CleanupStore.comparing) comparing else cleanup
    }

    private val collection by lazy {
        Empty(R.string.no_collection_files, R.string.no_collection_files_line, Shape.SHEETS,
            R.drawable.ic_collection)
    }

    private val cleanup by lazy {
        Empty(R.string.no_cleanup_files, R.string.no_cleanup_files_line, Shape.BIN)
    }

    private val comparing by lazy {
        Empty(R.string.still_comparing, R.string.still_comparing_line, Shape.SHEETS,
            R.drawable.ic_image)
    }

    /** Recent's words under its Downloads chip, with that place's arrow. */
    private val downloads by lazy {
        Empty(R.string.empty_recent, R.string.empty_recent_line, Shape.SHEETS,
            R.drawable.ic_download)
    }
}
