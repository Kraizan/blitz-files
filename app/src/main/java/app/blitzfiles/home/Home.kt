package app.blitzfiles.home

import android.content.Context
import android.database.CharArrayBuffer
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.StatFs
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import app.blitzfiles.BuildConfig
import app.blitzfiles.NativeCore
import app.blitzfiles.R
import app.blitzfiles.cleanup.CleanupStore
import app.blitzfiles.collections.Collections
import app.blitzfiles.collections.Member
import app.blitzfiles.collections.Suggestions
import app.blitzfiles.core.ICON_APK
import app.blitzfiles.core.ICON_ARCHIVE
import app.blitzfiles.core.ICON_AUDIO
import app.blitzfiles.core.ICON_DOCUMENT
import app.blitzfiles.core.ICON_IMAGE
import app.blitzfiles.core.ICON_PDF
import app.blitzfiles.core.ICON_SHEET
import app.blitzfiles.core.ICON_VIDEO
import app.blitzfiles.core.PackedList
import app.blitzfiles.core.Perf
import app.blitzfiles.core.Prefs
import app.blitzfiles.core.StorageFolders
import app.blitzfiles.core.Work
import app.blitzfiles.core.endings
import app.blitzfiles.core.iconFor
import app.blitzfiles.core.outsideTestRoot
import app.blitzfiles.core.packList
import app.blitzfiles.core.storageRootPath
import app.blitzfiles.core.writeWhole
import app.blitzfiles.favourites.Favourites
import app.blitzfiles.preview.MediaIds
import app.blitzfiles.preview.Thumbnails
import app.blitzfiles.volumes.HomeVolumes
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask

private const val RECENT = 20
private const val CACHE_NAME = "home.bin"
private const val CACHE_MAGIC = 0x484f4d35
private const val APK_SELECTION = "${FileColumns.MIME_TYPE}='application/vnd.android.package-archive'"
private const val NEWEST_FIRST = "${FileColumns.DATE_ADDED} DESC, ${FileColumns._ID} DESC"
private const val BIGGEST_FIRST = "${FileColumns.SIZE} DESC, ${FileColumns._ID} DESC"
/** Every file: folders have no type. */
private const val ANY_FILE = "${FileColumns.MIME_TYPE} IS NOT NULL"
private const val NOMEDIA_NAME = ".nomedia"
private const val NO_MEDIA = "/$NOMEDIA_NAME"
/** More than are shown: those under a folder marked .nomedia are only known at the end. */
private const val CANDIDATES = RECENT * 10
private val ARCHIVES = endings(ICON_ARCHIVE)
private val APK_ENDING = endings(ICON_APK).single()
private val PDF_ENDING = endings(ICON_PDF).single()

private fun media(type: Int): String {
    // A test folder marked .nomedia has no media types, so its files go by their names.
    if (BuildConfig.TEST_ROOT.isNotEmpty()) {
        return named(*when (type) {
            FileColumns.MEDIA_TYPE_IMAGE -> endings(ICON_IMAGE)
            FileColumns.MEDIA_TYPE_VIDEO -> endings(ICON_VIDEO)
            FileColumns.MEDIA_TYPE_AUDIO -> endings(ICON_AUDIO)
            else -> endings(ICON_PDF) + endings(ICON_DOCUMENT) + endings(ICON_SHEET)
        })
    }
    return "${FileColumns.MEDIA_TYPE}=$type"
}

private fun mediaFiles() = listOf(FileColumns.MEDIA_TYPE_IMAGE, FileColumns.MEDIA_TYPE_VIDEO,
    FileColumns.MEDIA_TYPE_AUDIO, FileColumns.MEDIA_TYPE_DOCUMENT)
    .joinToString(" OR ", "(", ")") { media(it) }

private fun named(vararg endings: String) =
    endings.joinToString(" OR ", "(", ")") { "${FileColumns.DATA} LIKE '%$it'" }

/** A kind of file, listed from everywhere in internal storage. */
enum class Category(
    val label: Int, private val where: () -> String, val recent: Boolean = false,
    /** One of "Free up space"'s lists, whose files its own scan found. */
    val cleanup: Boolean = false,
) {
    IMAGES(R.string.images, { media(FileColumns.MEDIA_TYPE_IMAGE) }),
    VIDEOS(R.string.videos, { media(FileColumns.MEDIA_TYPE_VIDEO) }),
    AUDIO(R.string.audio, { media(FileColumns.MEDIA_TYPE_AUDIO) }),
    DOCUMENTS(R.string.documents, { media(FileColumns.MEDIA_TYPE_DOCUMENT) }),
    APPS(R.string.apk_files, { APK_SELECTION }),
    PDFS(R.string.pdfs, { named(PDF_ENDING) }),
    ARCHIVE_FILES(R.string.archives, { named(*ARCHIVES) }),

    // The full list behind home's Recent, and its chips.
    RECENT(R.string.recent, { ANY_FILE }, true),
    RECENT_DOWNLOADS(R.string.recent, {
        "$ANY_FILE AND ${FileColumns.DATA} LIKE " +
            "'${storageRootPath()}/${StorageFolders.DOWNLOAD}/%'"
    }, true),
    RECENT_IMAGES(R.string.recent, { media(FileColumns.MEDIA_TYPE_IMAGE) }, true),
    RECENT_DOCUMENTS(R.string.recent, { media(FileColumns.MEDIA_TYPE_DOCUMENT) }, true),
    RECENT_VIDEOS(R.string.recent, { media(FileColumns.MEDIA_TYPE_VIDEO) }, true),

    /** The storage bar's Other: every file that is none of its four media types, biggest first. */
    OTHER(R.string.other_files, { "$ANY_FILE AND NOT ${mediaFiles()}" }),

    DUPLICATES(R.string.duplicates, { "" }, cleanup = true),
    LARGE_FILES(R.string.large_files, { "" }, cleanup = true),
    OLD_DOWNLOADS(R.string.old_downloads, { "" }, cleanup = true),
    SPARE_APKS(R.string.apk_files, { "" }, cleanup = true),
    SIMILAR_PHOTOS(R.string.similar_photos, { "" }, cleanup = true),

    /**
     * A collection the user made: its place goes on to say which, see [collectionPlace]. Its
     * place alone is the screen that lists them all.
     */
    COLLECTION(R.string.collection, { "" }),

    // Last: places, which are kept, hold the numbers of those before.
    OLD_FILES(R.string.old_files, { "" }, cleanup = true);

    val selection get() = where()

    /** Whether its order can be chosen. */
    val sortable get() = !recent && !cleanup && this != OTHER

    /** Stands where a folder's path would. No path holds a zero byte. */
    val place = byteArrayOf(0, ordinal.toByte())

    companion object {
        fun at(place: ByteArray): Category? {
            if (place.size < 2 || place[0] != 0.toByte()) return null
            val category = entries[place[1].toInt()]
            return category.takeIf { place.size == 2 || it == COLLECTION }
        }
    }
}

/** Where the collection of [id] is, as a folder's path says where a folder is. */
fun collectionPlace(id: String): ByteArray = Category.COLLECTION.place + id.toByteArray()

fun collectionId(place: ByteArray) = String(place, 2, place.size - 2, Charsets.UTF_8)

/** Whether [place] is the screen with all the collections. */
fun isCollectionsScreen(place: ByteArray) = place.contentEquals(Category.COLLECTION.place)

/**
 * The folders that ask to be left out of media, each ended by a slash. Recent lists nothing
 * under them.
 */
private fun noMedia(context: Context, signal: CancellationSignal): List<String> =
    context.contentResolver.query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        arrayOf(FileColumns.DATA), "${FileColumns.DISPLAY_NAME}='$NOMEDIA_NAME'", null, null, signal,
    )?.use {
        val out = ArrayList<String>()
        while (it.moveToNext()) it.getString(0)?.let { path -> out.add(path.removeSuffix(NOMEDIA_NAME)) }
        // The folder the test build lives in may be marked so.
        if (BuildConfig.TEST_ROOT.isNotEmpty()) {
            out.removeAll { folder -> "${BuildConfig.TEST_ROOT}/".startsWith(folder) }
        }
        out
    } ?: emptyList()

/** Whether Recent leaves the file out: other apps' own data, and folders marked to be left. */
private fun leftOut(path: CharArray, length: Int, root: String, unwanted: List<String>): Boolean =
    startsWith(path, length, root.length, "/Android/data/") ||
        startsWith(path, length, root.length, "/Android/obb/") ||
        unwanted.any { startsWith(path, length, 0, it) }

private fun startsWith(path: CharArray, length: Int, at: Int, prefix: String): Boolean {
    if (length - at < prefix.length) return false
    for (i in prefix.indices) if (path[at + i] != prefix[i]) return false
    return true
}

private fun endsWith(path: CharArray, length: Int, ending: String): Boolean {
    if (length < ending.length) return false
    for (i in ending.indices) {
        if (path[length - ending.length + i].lowercaseChar() != ending[i]) return false
    }
    return true
}

/** Images, videos, documents, PDFs, audio, downloads, app installers, archives, other files. */
const val TYPE_COUNTS = 9

/** What home shows. */
class HomeData(
    val total: Long,
    val free: Long,
    /** Bytes of images, videos, audio, documents and all other files. */
    val sizes: LongArray,
    /** In the order of the type buttons: see [TYPE_COUNTS]. */
    val counts: IntArray,
    /** Paths, newest first. */
    val recent: List<String>,
    /** When each of [recent] was added, seconds. */
    val added: LongArray,
) {
    /** False on a first start, when only [total] and [free] are known. */
    val counted get() = counts.isNotEmpty()

    fun write(file: File) = writeWhole(file) { stream ->
        val out = DataOutputStream(stream)
        out.writeInt(CACHE_MAGIC)
        out.writeLong(total)
        out.writeLong(free)
        sizes.forEach(out::writeLong)
        counts.forEach(out::writeInt)
        out.writeInt(recent.size)
        recent.forEach(out::writeUTF)
        added.forEach(out::writeLong)
    }

    companion object {
        fun uncounted(total: Long, free: Long) =
            HomeData(total, free, LongArray(5), IntArray(0), emptyList(), LongArray(0))

        /** Null if there is no usable cache. */
        fun read(file: File): HomeData? = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != CACHE_MAGIC) return null
                val total = input.readLong()
                val free = input.readLong()
                val sizes = LongArray(5) { input.readLong() }
                val counts = IntArray(TYPE_COUNTS) { input.readInt() }
                val count = input.readInt()
                if (count !in 0..RECENT) return null
                val recent = List(count) { input.readUTF() }
                HomeData(total, free, sizes, counts, recent, LongArray(count) { input.readLong() })
            }
        } catch (e: IOException) {
            null
        }
    }
}

/** Home's numbers, shared by every activity instance. All but the worker's part is main-thread. */
object HomeStore {
    var data: HomeData? = null
        private set
    var onChange: (() -> Unit)? = null

    private var reading: FutureTask<HomeData?>? = null

    /** There was a row of collections when home was last made: room is kept for it. */
    @Volatile
    var collectionsExpected = false
        private set

    /** A test build's made-up total, free and sizes, which win until the process ends. */
    private var madeUp: Triple<Long, Long, LongArray>? = null

    /** [real] as it is to be shown. */
    private fun shown(real: HomeData): HomeData = madeUp?.let { (total, free, sizes) ->
        HomeData(total, free, sizes, real.counts, real.recent, real.added)
    } ?: real

    /** The saved numbers, or on a first start the space alone. */
    private fun last(context: Context): HomeData? {
        // Read with home's numbers, so that they are there in the first frame.
        Favourites.load(context)
        HomeVolumes.load(context)
        collectionsExpected = Collections.onHome(context)
        // What was suggested before is on home from its first frame, or not until next time.
        Suggestions.load(context)
        val file = file(context)
        // Where it was before, which Android may clear.
        if (!file.exists()) File(context.cacheDir, CACHE_NAME).renameTo(file)
        return HomeData.read(file) ?: try {
            val space = StatFs(storageRootPath())
            HomeData.uncounted(space.totalBytes, space.availableBytes)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** It names files, so it is kept where no backup or transfer takes it. */
    private fun file(context: Context) = File(context.noBackupFilesDir, CACHE_NAME)

    private fun save(context: Context, data: HomeData) {
        // If it can't be written, the next launch shows older numbers.
        data.write(file(context))
    }

    /** Reads the last numbers off the main thread, so that the first frame needn't. */
    fun preload(context: Context): FutureTask<HomeData?>? {
        if (cacheRead) return null
        reading?.let { return it }
        val app = context.applicationContext
        return FutureTask { last(app) }.also {
            reading = it
            Thread(it, "blitz-numbers").start()
        }
    }

    /**
     * For test builds: [numbers] is total, free, then videos, images, apps and system, other
     * files, audio and documents, all in GB with commas between. Apps and system is what the
     * rest leaves, so its number is not used.
     */
    fun makeUp(numbers: String) {
        val gb = numbers.split(',').map { ((it.trim().toDoubleOrNull() ?: 0.0) * 1e9).toLong() }
        if (gb.size < 8) return
        val (total, free, videos, images) = gb
        madeUp = Triple(total, free, longArrayOf(images, videos, gb[6], gb[7], gb[5]))
        data = shown(data?.takeIf { it.counted } ?: HomeData(
            0, 0, LongArray(5), IntArray(TYPE_COUNTS), emptyList(), LongArray(0)))
        onChange?.invoke()
    }

    private var cacheRead = false
    private var running: CancellationSignal? = null
    private var again = false
    /** MediaStore's state when [data] was last queried. Used on the home thread only. */
    private var seen: String? = null

    /** The last known numbers. The first call reads the small cache file. */
    fun cached(context: Context): HomeData? {
        if (!cacheRead) {
            cacheRead = true
            data = (reading?.get() ?: last(context))?.let(::shown)
        }
        return data
    }

    /** Queries again if MediaStore has changed. A failure keeps the old numbers. */
    fun refresh(context: Context) {
        if (running != null) {
            again = true
            return
        }
        val app = context.applicationContext
        val signal = CancellationSignal()
        running = signal
        val old = data
        Work.home.execute {
            val fresh = try {
                load(app, old, signal)
            } catch (e: Exception) {
                null
            }
            Work.main.post {
                running = null
                if (fresh != null) {
                    data = shown(fresh)
                    onChange?.invoke()
                }
                if (again) {
                    again = false
                    refresh(app)
                }
            }
        }
    }

    /** The next [refresh] counts again even if MediaStore hasn't changed. */
    fun invalidate() {
        Thumbnails.dropIds()
        Work.home.execute { seen = null }
    }

    fun cancel() {
        again = false
        running?.cancel()
    }

    /** Null if nothing has changed or the query failed. */
    private fun load(context: Context, old: HomeData?, signal: CancellationSignal): HomeData? {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        if (BuildConfig.TEST_ROOT.isNotEmpty()) {
            Thumbnails.ids = queryIds(context, signal)
            return testData(context).also { save(context, it) }
        }
        // Read before the query, so that a change during it is seen next time.
        val stamp = MediaStore.getVersion(context, volume) + ":" +
            MediaStore.getGeneration(context, volume)
        // A deleted file needn't move the generation, so the thumbnails on show are checked too.
        if (stamp == seen && old != null && old.recent.all { File(it).isFile }) return null

        val start = Perf.now()
        val root = storageRootPath()
        val downloads = "$root/${StorageFolders.DOWNLOAD}"
        val scan = scan(context, volume, root, signal) ?: return null
        Thumbnails.ids = scan.ids.build()
        val (recent, added) = newest(scan)
        val sizes = scan.sizes
        val counts = scan.counts
        val rows = scan.rows
        signal.throwIfCanceled()
        // What the Downloads tile opens, counted the way its folder counts it.
        counts[5] = PackedList(
            NativeCore.listDir(downloads.toByteArray(), Prefs.flags(context))).count
        val space = StatFs(root)
        val fresh = HomeData(space.totalBytes, space.availableBytes, sizes, counts, recent,
            added.copyOf(recent.size))
        seen = stamp
        Perf.log("homeData ms=${Perf.ms(start)} rows=$rows")
        save(context, fresh)
        return fresh
    }

    /** What one pass over MediaStore's table adds up. */
    private class Scan {
        val sizes = LongArray(5)
        val counts = IntArray(TYPE_COUNTS)
        /** The newest files and when each was added. */
        val candidates = ArrayList<String>(CANDIDATES)
        val addedTo = LongArray(CANDIDATES)
        /** Folders marked to be left out of Recent. */
        val unwanted = ArrayList<String>()
        var rows = 0
        val ids = MediaIds.Builder()
    }

    private fun scan(
        context: Context, volume: String, root: String, signal: CancellationSignal,
    ): Scan? {
        val cursor = context.contentResolver.query(
            MediaStore.Files.getContentUri(volume),
            arrayOf(FileColumns.DATA, FileColumns.MEDIA_TYPE, FileColumns.SIZE,
                FileColumns.DATE_ADDED, FileColumns._ID),
            // One pass over the table: the folders marked to be left come with the files.
            "$ANY_FILE OR ${FileColumns.DISPLAY_NAME}='$NOMEDIA_NAME'", null, NEWEST_FIRST, signal,
        ) ?: return null
        val scan = Scan()
        cursor.use {
            val buffer = CharArrayBuffer(512)
            while (it.moveToNext()) {
                if (it.position % 256 == 0) signal.throwIfCanceled()
                it.copyStringToBuffer(0, buffer)
                if (buffer.sizeCopied == 0 ||
                    outsideTestRoot(buffer.data, buffer.sizeCopied)) continue
                scan.count(it, buffer.data, buffer.sizeCopied, root)
            }
        }
        return scan
    }

    /** Adds the row [row] is on, whose path is the first [length] of [path]. */
    private fun Scan.count(row: Cursor, path: CharArray, length: Int, root: String) {
        rows++
        if (endsWith(path, length, NO_MEDIA)) {
            unwanted.add(String(path, 0, length - NO_MEDIA.length + 1))
            return
        }
        // Where its bytes and its count go.
        val kind = when (row.getInt(1)) {
            FileColumns.MEDIA_TYPE_IMAGE -> 0
            FileColumns.MEDIA_TYPE_VIDEO -> 1
            FileColumns.MEDIA_TYPE_AUDIO -> 2
            FileColumns.MEDIA_TYPE_DOCUMENT -> 3
            else -> -1
        }
        val apk = kind < 0 && endsWith(path, length, APK_ENDING)
        // Images and videos, which have previews.
        if (kind == 0 || kind == 1) ids.add(path, length, row.getLong(4))
        sizes[if (kind >= 0) kind else 4] += row.getLong(2)
        if (isHidden(path, length, root.length)) return
        when (kind) {
            0 -> counts[0]++
            1 -> counts[1]++
            2 -> counts[4]++
            3 -> counts[2]++
            else -> counts[8]++
        }
        if (apk) counts[6]++
        if (endsWith(path, length, PDF_ENDING)) counts[3]++
        else if (ARCHIVES.any { ending -> endsWith(path, length, ending) }) counts[7]++
        if (candidates.size < CANDIDATES && !leftOut(path, length, root, emptyList())) {
            addedTo[candidates.size] = row.getLong(3)
            candidates.add(String(path, 0, length))
        }
    }

    /** The newest files that are there and wanted, and when each was added. */
    private fun newest(scan: Scan): Pair<List<String>, LongArray> {
        val recent = ArrayList<String>(RECENT)
        val added = LongArray(RECENT)
        for ((i, file) in scan.candidates.withIndex()) {
            if (recent.size == RECENT) break
            if (scan.unwanted.none(file::startsWith) && File(file).isFile) {
                added[recent.size] = scan.addedTo[i]
                recent.add(file)
            }
        }
        return recent to added
    }

}

/**
 * Reads the ids for a list's pictures, ahead of and apart from the home numbers: a scan of only
 * the images and videos, which opening a folder doesn't cancel.
 */
fun loadMediaIds(context: Context) {
    val app = context.applicationContext
    Thumbnails.loadIds { queryIds(app, CancellationSignal()) }
}

/** The ids of the images and videos. A test build's home asks only for these. */
private fun queryIds(context: Context, signal: CancellationSignal): MediaIds? = query(context,
    arrayOf(FileColumns.DATA, FileColumns._ID),
    "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}," +
        "${FileColumns.MEDIA_TYPE_VIDEO})", NEWEST_FIRST, signal) {
    val ids = MediaIds.Builder()
    while (it.moveToNext()) {
        val path = it.getString(0) ?: continue
        if (!outsideTestRoot(path.toCharArray(), path.length)) ids.add(path, it.getLong(1))
    }
    ids.build()
}

/** A file in the test folder. */
private class TestFile(val path: String, val name: String, val size: Long, val modified: Long)

/** The test folder's own files, newest first, whatever MediaStore makes of them. */
private fun testFiles(context: Context): List<TestFile> {
    val files = ArrayList<TestFile>()
    val folders = ArrayDeque(listOf(storageRootPath()))
    val values = LongArray(2)
    while (folders.isNotEmpty() && files.size < 20_000) {
        val folder = folders.removeFirst()
        val dir = folder.toByteArray()
        val list = PackedList(NativeCore.listDir(dir, Prefs.flags(context)))
        for (i in 0 until list.count) {
            val name = String(list.bytes, list.start(i), list.end(i) - list.start(i))
            if (name.startsWith(".")) continue
            val path = "$folder/$name"
            if (list.type(i) == PackedList.DIRECTORY) folders.add(path)
            else if (NativeCore.statEntries(dir, list.bytes, i, 1, values) == 1) {
                files.add(TestFile(path, name, maxOf(0L, values[0]), values[1]))
            }
        }
    }
    files.sortByDescending { it.modified }
    return files
}

/** Home's numbers from [testFiles]. */
private fun testData(context: Context): HomeData {
    val root = storageRootPath()
    val downloads = "$root/${StorageFolders.DOWNLOAD}/"
    val sizes = LongArray(5)
    val counts = IntArray(TYPE_COUNTS)
    val files = testFiles(context)
    for (file in files) {
        // Where its bytes and its count go, as in the real count.
        val kind = iconFor(file.name)
        if (kind !in MEDIA_KINDS) {
            sizes[4] += file.size
            counts[8]++
        }
        when (kind) {
            ICON_IMAGE -> { sizes[0] += file.size; counts[0]++ }
            ICON_VIDEO -> { sizes[1] += file.size; counts[1]++ }
            ICON_AUDIO -> { sizes[2] += file.size; counts[4]++ }
            ICON_PDF -> { sizes[3] += file.size; counts[2]++; counts[3]++ }
            ICON_DOCUMENT, ICON_SHEET -> { sizes[3] += file.size; counts[2]++ }
            ICON_APK -> counts[6]++
            ICON_ARCHIVE -> counts[7]++
        }
        if (file.path.startsWith(downloads)) counts[5]++
    }
    val space = StatFs(root)
    val recent = files.take(RECENT)
    return HomeData(space.totalBytes, space.availableBytes, sizes, counts,
        recent.map { it.path }, LongArray(recent.size) { recent[it].modified })
}

/** The kinds that a test folder's images, videos, audio and documents have. */
private val MEDIA_KINDS = intArrayOf(
    ICON_IMAGE, ICON_VIDEO, ICON_AUDIO, ICON_PDF, ICON_DOCUMENT, ICON_SHEET)

/** Whether a test file belongs to [category]. */
private fun holds(category: Category, file: TestFile): Boolean {
    val kind = iconFor(file.name)
    val document = kind == ICON_DOCUMENT || kind == ICON_SHEET || kind == ICON_PDF
    return when (category) {
        Category.IMAGES, Category.RECENT_IMAGES -> kind == ICON_IMAGE
        Category.VIDEOS, Category.RECENT_VIDEOS -> kind == ICON_VIDEO
        Category.AUDIO -> kind == ICON_AUDIO
        Category.DOCUMENTS, Category.RECENT_DOCUMENTS -> document
        Category.APPS -> kind == ICON_APK
        Category.PDFS -> kind == ICON_PDF
        Category.ARCHIVE_FILES -> kind == ICON_ARCHIVE
        Category.COLLECTION -> false
        Category.RECENT -> true
        Category.OTHER -> kind !in MEDIA_KINDS
        Category.RECENT_DOWNLOADS -> file.path.startsWith(
            "${storageRootPath()}/${StorageFolders.DOWNLOAD}/")
        Category.DUPLICATES, Category.LARGE_FILES, Category.OLD_DOWNLOADS,
        Category.SPARE_APKS, Category.SIMILAR_PHOTOS, Category.OLD_FILES -> false
    }
}

/** [paths] and when each was added, as a category's files. */
private fun packed(
    paths: List<String>, added: LongArray, signal: CancellationSignal, sizes: LongArray? = null,
): CategoryFiles {
    val cursor = MatrixCursor(arrayOf(FileColumns.DATA), paths.size)
    paths.forEach { cursor.addRow(arrayOf(it)) }
    return CategoryFiles(pack(cursor, signal, skipHidden = false, null) {}, added, sizes)
}

/** What home already has of Recent, to show at once. Null if it has none. */
fun homeRecent(): CategoryFiles? {
    val data = HomeStore.data?.takeIf { it.recent.isNotEmpty() } ?: return null
    return packed(data.recent, data.added, CancellationSignal())
}

/** Whether the file, or a folder between it and the storage root, is hidden. */
private fun isHidden(path: CharArray, length: Int, rootLength: Int): Boolean {
    for (i in rootLength until length - 1) if (path[i] == '/' && path[i + 1] == '.') return true
    return false
}

/** A category's files: a packed list, and when each was added. */
class CategoryFiles(
    val list: ByteArray, val dates: LongArray,
    /** For a list that is sorted by size. */
    val sizes: LongArray? = null,
    /** For identical files: the number of the set each is in. */
    val sets: IntArray? = null,
)

/**
 * The files of [category], newest first. Null if the query failed or [signal] was cancelled.
 * Blocking. No object is made for each file.
 */
fun queryCategory(
    context: Context, category: Category, signal: CancellationSignal,
    /** Whether each file's size is needed too, to sort by. */
    bySize: Boolean = false,
    /** Where the list is, which says which collection a collection's list is. */
    place: ByteArray = category.place,
): CategoryFiles? {
    if (category == Category.COLLECTION) {
        return memberFiles(Collections.check(context, collectionId(place)), bySize)
    }
    if (category.cleanup) return CleanupStore.files(category)
    // The test build lists from the same source as its home.
    if (BuildConfig.TEST_ROOT.isNotEmpty()) {
        val files = testFiles(context).filter { holds(category, it) }
            .let { found -> if (category == Category.OTHER) found.sortedByDescending { it.size } else found }
        return packed(files.map { it.path }, LongArray(files.size) { files[it].modified }, signal,
            if (category == Category.OTHER || bySize) LongArray(files.size) { files[it].size }
            else null)
    }
    val unwanted = if (!category.recent) null else try {
        noMedia(context, signal)
    } catch (e: Exception) {
        return null
    }
    val order = if (category == Category.OTHER) BIGGEST_FIRST else NEWEST_FIRST
    val sized = category == Category.OTHER || bySize
    val columns = if (sized) arrayOf(FileColumns.DATA, FileColumns.DATE_ADDED, FileColumns.SIZE)
        else arrayOf(FileColumns.DATA, FileColumns.DATE_ADDED)
    return query(context, columns, category.selection, order, signal) {
        var dates = LongArray(1024)
        var sizes = LongArray(if (sized) 1024 else 0)
        val list = pack(it, signal, skipHidden = true, unwanted) { index ->
            if (index >= dates.size) dates = dates.copyOf(dates.size * 2)
            dates[index] = it.getLong(1)
            if (sized) {
                if (index >= sizes.size) sizes = sizes.copyOf(sizes.size * 2)
                sizes[index] = it.getLong(2)
            }
        }
        CategoryFiles(list, dates, sizes.takeIf { sized })
    }
}

/** A collection's files as last seen, to show at once; storage is asked afterwards. */
fun storedCollection(context: Context, place: ByteArray, bySize: Boolean): CategoryFiles =
    memberFiles(Collections.stored(context, collectionId(place)), bySize)

/** [members], the newest added first. The date of each is when it was added. */
private fun memberFiles(members: List<Member>, bySize: Boolean) = CategoryFiles(
    packList(members.map { it.path }, ByteArray(members.size) {
        if (members[it].folder) PackedList.DIRECTORY.toByte() else 0
    }),
    LongArray(members.size) { members[it].added },
    if (bySize) LongArray(members.size) { members[it].size } else null)

private fun <T> query(
    context: Context, columns: Array<String>, selection: String?, order: String,
    signal: CancellationSignal, read: (Cursor) -> T,
): T? = try {
    context.contentResolver.query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        columns, selection, null, order, signal,
    )?.use(read)
} catch (e: Exception) {
    null
}

/** Packs the paths in the first column. [added] gets each packed entry's index, at its row. */
private inline fun pack(
    cursor: Cursor, signal: CancellationSignal, skipHidden: Boolean,
    /** Folders Recent leaves out, or null for any other list. */
    unwanted: List<String>?, added: (Int) -> Unit,
): ByteArray {
    val root = storageRootPath()
    val rootLength = root.length
    val buffer = CharArrayBuffer(512)
    var offsets = IntArray(1024)
    var blob = ByteArray(64 * 1024)
    var count = 0
    var size = 0
    while (cursor.moveToNext()) {
        if (cursor.position % 256 == 0) signal.throwIfCanceled()
        cursor.copyStringToBuffer(0, buffer)
        val length = buffer.sizeCopied
        if (length == 0 || outsideTestRoot(buffer.data, length) ||
            skipHidden && isHidden(buffer.data, length, rootLength) ||
            unwanted != null && leftOut(buffer.data, length, root, unwanted)) continue
        // UTF-8 takes at most three bytes for each char.
        if (size + length * 3 > blob.size) blob = blob.copyOf(maxOf(blob.size * 2, size + length * 3))
        if (count + 1 >= offsets.size) offsets = offsets.copyOf(offsets.size * 2)
        size = encode(buffer.data, length, blob, size)
        added(count)
        offsets[++count] = size
    }
    // The type bytes stay zero: MediaStore's paths are only read as paths.
    val out = ByteArray(4 + (count + 1) * 4 + count + size)
    val header = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
    header.putInt(count)
    header.asIntBuffer().put(offsets, 0, count + 1)
    blob.copyInto(out, out.size - size, 0, size)
    return out
}

/** Writes [chars] as UTF-8 at [at] and returns where it ended. */
private fun encode(chars: CharArray, length: Int, out: ByteArray, at: Int): Int {
    var end = at
    var i = 0
    while (i < length) {
        var point = chars[i++].code
        if (point < 0x80) {
            out[end++] = point.toByte()
            continue
        }
        if (point in 0xD800..0xDFFF) {
            point = if (point < 0xDC00 && i < length && Character.isLowSurrogate(chars[i])) {
                Character.toCodePoint(point.toChar(), chars[i++])
            } else {
                '?'.code
            }
        }
        if (point < 0x80) {
            out[end++] = point.toByte()
        } else if (point < 0x800) {
            out[end++] = (0xC0 or (point shr 6)).toByte()
            out[end++] = (0x80 or (point and 0x3F)).toByte()
        } else if (point < 0x10000) {
            out[end++] = (0xE0 or (point shr 12)).toByte()
            out[end++] = (0x80 or (point shr 6 and 0x3F)).toByte()
            out[end++] = (0x80 or (point and 0x3F)).toByte()
        } else {
            out[end++] = (0xF0 or (point shr 18)).toByte()
            out[end++] = (0x80 or (point shr 12 and 0x3F)).toByte()
            out[end++] = (0x80 or (point shr 6 and 0x3F)).toByte()
            out[end++] = (0x80 or (point and 0x3F)).toByte()
        }
    }
    return end
}
