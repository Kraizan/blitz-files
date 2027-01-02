# Blitz Files

A file manager for Android whose reason to exist is speed. v1 wins on browse and search.

## v1 scope

In: home screen, browse, search by name and folder, thumbnails, open, share, select, copy, move,
rename, new folder, sort, recycle bin with undo, storage overview.

Added in 0.3.0: similar names in search, ZIP files, free up space (duplicates, large files, old
downloads, APK files), favourites, SD cards and USB drives.

RAR (4 and 5) and 7z files open and extract as ZIP files do. They are not made.

Search inside PDFs. Titles for PDFs whose names say nothing, and more like this one.

Collections that the user makes. Similar photos, old files and unused apps in Free up space.

Later: grouped results by month, text inside photos and scans.

Out: cloud storage, network drives, root access.

Apps to beat: Samsung My Files and Files by Google.

## Targets

Provisional until baselined on the test phone, release build, median of 10+ runs.
Competitors are measured on the same phone with the same fixtures.

| Metric | Target |
|---|---|
| Cold start to first real file list | < 250 ms |
| Open a 10,000-entry folder, first frame | < 100 ms |
| Search keystroke to results, 500k indexed files | < 16 ms |
| Scroll a 10,000-entry folder | no janky frames |
| Release APK | < 2 MB (now about 2.5 MB) |

Never claim a number that has not been measured on a real device.

## Decisions

- Kotlin + Android Views + RecyclerView. No Compose, AppCompat, Material library, DI
  framework or Room: each adds startup work or APK size.
- Rust native core through JNI for directory listing, sorting, indexing and search. Chosen
  over C++ for memory safety at equal speed. `unsafe` is confined to the JNI, syscall and
  mmap modules. Panics are caught at the JNI boundary and returned as errors.
- Built with cargo for arm64-v8a, armeabi-v7a and x86_64. A release has one APK for each of the
  two ARM ones; the App Bundle has all three.
  Few crates: each one costs size and trust.
- Blood was considered and deferred: pre-alpha, known ownership-checker gaps, arm64 only.
  After v1 works, port indexSearch alone and compare the two on the phone.
- minSdk 30, so there is exactly one storage permission model (All files access).
  targetSdk 36 (Google Play minimum since 2026-08-31).
- No INTERNET permission, analytics or ads, so no cloud or network storage.
- What other apps ask for (share to Blitz, pick a file, open with Blitz) runs in `external/`, in a
  process of its own, so that it can't disturb Blitz as the user left it.
- Android backup takes settings, favourites, folder sorting, collections and which suggestions
  were answered (hashes only), nothing else (res/xml).
- applicationId and namespace `app.blitzfiles`. It is permanent once published.

## Layout

    app/src/main/java/app/blitzfiles/   Kotlin UI
    app/src/main/res/                   resources
    app/src/test/                       tests that need no phone
    native/                             Rust workspace: the library `blitz`, `core` (listing,
                                        sorting, index, text) and `ops` (file operations, bin)
    compare/                            timings against other file managers, with results
    docs/                               this page and the README's images

## Native contract (`NativeCore.kt`, `native/`)

    object NativeCore {
        external fun listDir(path: ByteArray, flags: Int): ByteArray
        external fun statEntries(dir: ByteArray, listing: ByteArray, from: Int, count: Int, out: LongArray): Int
        external fun indexOpen(cacheFile: ByteArray, root: ByteArray): Int
        external fun indexRefresh(): Int
        external fun indexSearch(query: ByteArray, limit: Int, ticket: Int): ByteArray
        external fun indexCancel(ticket: Int)
    }

Paths are raw bytes because Linux filenames need not be valid UTF-8.

Packed list format, little-endian, returned by listDir and indexSearch:

    i32 count            (negative = -errno, nothing follows)
    i32 offset[count+1]  (into blob)
    u8  type[count]      (0 file, 1 directory, 2 symlink, 3 other)
    u8  blob[]           (names for listDir, full paths for indexSearch)

- listDir uses getdents64 with a large buffer and does not stat. It returns entries already
  sorted: directories first, then natural case-insensitive order. Flag bit 0 = show hidden.
- Size and mtime are loaded lazily for visible rows only, through statEntries, off the
  main thread. `out` holds size, mtime-seconds pairs, with -1 for failures.
- Rows decode their name at bind time. No per-file object is allocated for a listing.

Later additions, all in the Kotlin `Native*` files: indexList and indexCountIn (a folder from the index, and how much it holds), sortListing,
indexSearchFiltered, indexCount, indexCancel, folderSizes and folderSizesCancel; and the file operations: jobStart, jobProgress,
jobCancel and jobEnd around copy, moveTo, trash, restore, restoreTo and deleteForever, plus rename,
createDir, listTrash and listLeftovers. Operations return a report with a result per item.
`documents/NativeDocs.kt` is the index of documents, their titles, and what is like what.

## Index

- Folders open from the index first; the disk is read afterwards and any difference is applied.

- Flat arrays: name arena, name offsets, parent id, type, plus mtime per directory.
- Search is a case-folded linear substring scan of the arena, split across cores.
- Persisted to one file and mmapped at launch, so search works before any rescan.
- Refresh walks and reads every folder again. If no name, type or place differs from the index,
  nothing is written and nothing on screen is looked at again.
- The cache is disposable: on bad magic, version or bounds, delete it and rebuild.

## Inside documents

- Android reads the text (`PdfRenderer`, or `PdfRendererPreV` with S extension 13), in an isolated
  process, one PDF at a time at background priority. Phones with neither have no search inside.
- Only PDFs on the phone's own storage. New and changed ones (path, size, time), newest first; a
  moved or renamed one isn't read again. Limits per file (`DocumentLimits`): 50 pages, 512K
  characters, 4,000 different words, 200 MB, 20 s, 8 s a call, 384 MB of memory. Locked, scanned
  and failing files are remembered; one that fails twice isn't tried again, and one that failed
  once waits behind those not yet tried.
- Short slices while Blitz is in front and left alone. A touch or a key stops them at the next
  page; the reader's process and the pages read are kept for half a minute, to go on from. The
  rest by a job that runs only charging and idle. Nothing on low battery or in battery saver.
- What is read is written eight documents at a time, so being killed loses no more. If writing
  fails, as with full storage, reading stops until the screen is opened again or files change.
- One process writes: it holds a lock on the folder. The process for other apps' requests, or
  any second opener, only reads, and never removes anything.
- The index (`native/core/src/docs`) keeps each document's different words and the first page of
  each, in immutable mapped segments merged by size, and a list of documents written whole. No
  text. It is in `noBackupFilesDir`; damaged, it is built again; turned off, it is deleted.
- A title is the biggest text near the top of the first page (`view/pdf/PdfTitle.kt`, shapes
  only, no words; none rather than a doubtful one). Android gives no text size, so lines are
  selected to learn where they are drawn: 60 lines and 500 ms at most. Asked for after the text,
  while the file is open. Files read before titles get one look at their first page.
- A title is shown only for a name that says nothing (`docs/names.rs`): no word left once numbers
  and ids are set aside, one word with a number, or one that three documents share.
- Documents like one (`docs/alike.rs`): shared words weighed by rarity, first three pages, or one
  title with a little in common. Copies first. Worked out on the tap; nothing is kept.
- `similar/`: titles in rows are looked up with the sizes of the rows on screen, and checked
  against the file. "More like this" is a place of its own (a 1 byte, then the path), listed as
  the file first and then read again for the matches.
- Names are searched first and shown as before. Matches inside follow under "Inside PDFs", once the
  name results are complete, and the next key cancels them. The line a match is on is read from the
  file only for rows on screen.

## Collections

- Only the user makes them. Blitz once found groups by itself; most said nothing, so that is gone.
  Searches saved in it are taken over once, and its files removed.
- A collection is a list of paths, or a saved search that fills itself. Files stay where they are.
  Taking one out never touches a file. Deleting a collection keeps its files unless the user
  chooses to move them to the recycle bin too; a saved search's are its matches by name and
  filters only. Both can be undone.
- Members follow a rename, move, delete or restore made in Blitz (`ops/Follow.kt`). One that has
  gone is kept but not shown, so it is back if the file is.
- `filesDir/collections.bin` is backed up and written whole or not at all; a damaged one is set
  aside. Home reads one small file of its own, never the collections, into room of fixed height.

## Suggested collections

- Offered, never made: nothing changes until one is accepted. Three files at least.
- Series of documents (`docs/series.rs`): every two share half their weighed words, 30 words at
  least each, copies counted once, none already in a collection. Named by the title they all have
  or the words their names all start with; else the name is asked for. Documents like two or more
  of a collection's are offered to it. One pass over the word index, after reading, only when the
  documents, collections or searches have changed.
- A search made three times, ten minutes apart or more, that found 3 to 50 files is offered as a
  saved search. A search counts when a result of it is opened or the keyboard's search key is
  pressed, with no filter on. The last 100, for 90 days, in `noBackupFilesDir`, never backed up.
- An answered one stays away (`collections/Suggest.kt`). `filesDir/suggestions.bin` holds hashes
  of its files (path; size and time; name and size) and of the search. A series is the same while
  half of the smaller set is shared, and what joins it is added to the answer; from another source,
  half of what is offered has to be shared. After two refusals nothing is offered to a collection.
- Home shows three as they were last worked out, from its first frame, and never changes them by
  itself. One shown on seven days with no answer is only in the list.
- A suggestion is looked at on a screen of its own (`collections/SuggestionScreen.kt`): each
  file with its picture, name, document title, folder and date; a tap opens it and Back returns.
  A file can be left out, and counts as answered with the rest. A search with files left out
  becomes a collection of the ones kept, not a saved search.

## Free up space

- The last results are shown at once, and only what changed since is worked out: new photos are
  read and compared with the rest. A job does the same while charging and idle.
- Old files: anywhere but `Android`, neither written, moved nor opened in Blitz for a year, and in
  no other list; no photos or videos. Android doesn't tell when another app opened a file. One
  copied to the phone counts from its arrival.
- Unused apps (`apps/`): needs Usage access, asked for when the list is opened. Never offered:
  system apps, and those that hold a role such as keyboard, launcher or VPN. An app with no
  record of use is listed apart. Android confirms every uninstall.

## Filters and sorting

- A search of a large index is split into 64 parts, taken in turn by the caller and up to seven
  threads that are kept for it (`core/src/pool.rs`), so that none are started for a keystroke. They
  sleep when idle and take the caller's priority; a background caller searches alone.
- With filters and no word, results are files; folders only when Folders is chosen.

- A search is narrowed by types, folders, and bounds on time and size, and ordered by best match,
  newest or largest. The index holds no sizes or times: the engine stats only entries that already
  pass everything else, on several threads, stopping at the next keystroke. By best match it stops
  once it has enough; newest, largest and a filter without words read every candidate. What was
  read is kept until the search closes or storage changes. Without words, hidden files are left out
  unless shown. Cards and drives are searched and filtered like the phone.
- sortListing takes flags: folders first, folder sizes known, and input not in name order
  (categories). Without folder sizes, a sort by size keeps folders first, by name.
- Folder totals: every file below, no link followed, hidden files as the listing shows, on three
  threads, kept in memory. A change drops what it touched and marks the folders above to be added up
  again; so does coming back to the app. A folder opens at once with what is known, and is put in
  order once, when no finger is down.

## Similar photos

Photos that look almost the same: burst shots, and resized, recompressed or resent copies. A wrong
match can cost a photo, so every limit leans towards missing one. `cleanup/`: `Fingerprint`,
`Likeness` and `Similar` need no Android; `PhotoScan` decodes, `PrintCache` keeps.

- While Free up space is open, after its other lists, or by its job, on background threads. JPEG, PNG, WebP, HEIC; no GIF, animation, side under 200 px, hidden
  file or other apps' data. Decoded subsampled and upright; the EXIF thumbnail is never used, as
  an editor may have left an old one.
- Candidates share a part of two 64-bit hashes. They are confirmed on a 48 x 48 grey and an 8 x 8
  colour picture and on proportions, moved and scaled a little to allow for a burst or a crop.
- Text, screenshots and paper also have to agree block for block at 1024 px. Featureless and dark
  pictures match nothing.
- Each photo is compared with its set's best only, so sets can't drift. Best: most pixels, then
  largest file, then the original over a messenger's copy. Of identical files the newest stands
  for all; they are Duplicates' business.
- Fingerprints are kept in the cache folder by path, size and time, about 2.5 kB a photo. A
  damaged file is kept as far as it is sound.
- Deleting every file of a set, here or in Duplicates, asks first. Nothing is selected by itself.
- `SimilarTest` makes its pictures and writes hits and false matches to
  `app/build/reports/similar.txt`. Known misses: bursts that move much, or that have a large plain
  area with sharp detail beside it (taken for a page), and crops of more than about 4%. A single
  changed character in a document may not be caught.

## Background work

- Heavy work takes turns (`core/Turns.kt`), a unit at a time: one operation, one folder add-up,
  one walk, one photo, one PDF. Priorities: what the user asked for and watches
  (operations, folder sizes), which never waits; then index walks, photo comparison, PDF reading. A unit waits while anything higher is under way, and `Cancel` calls a wait off.
- A walk that a search is waiting for, and the first one, don't wait for a turn.
- What the user does to collections has a thread of its own, behind no reading.
  Search inside PDFs runs below name search in priority.

## Staying up to date

- On coming back, the index is walked again, at background priority unless the user is
  searching. Walks are 30 seconds apart at least, and twice as far each time while differences
  keep coming, up to five minutes; opening search, or a change Blitz made, ends that. Results on
  screen change only where they differ, with the entry at the top kept there, and not under a
  finger.
- A PDF that another app rewrites under its old name, with no file added, renamed or removed, is
  read again at the next start, or by the job that runs while charging.
- The folder or category on screen is compared with storage on coming back, and while visible when
  it changes: a FileObserver on that one folder, or a MediaStore observer for categories and home,
  gathered to at most one look in 1.5 seconds; a stream of MediaStore changes to fewer, down to
  one in 12 seconds. In a folder sorted by date or size only the entries the events name are
  read again, all of them after more than 500 events, as the system may have dropped some.
  Nothing is watched while the screen is not visible.
- Search results come 200 at a time, and five times as many as there are when the list nears its
  end. The true number is counted after the first are on their way, except with a size or date,
  which only reading every file could tell.

## Known platform limits

- `/storage/emulated/0` goes through FUSE, which dominates listing cost. Batch and avoid stats.
- `Android/data` and `Android/obb` are not readable on Android 11+, even with All files access.

## Code rules

- One class, one job. The Activity holds only what must be in an Activity.
- One place per fact: storage folders, file types, type bits and result codes are each defined once
  per language, and a test fails when Kotlin and Rust differ.
- No bare numbers for looks, times or limits. A name says what the value is for. What the look is
  made of is in `design/` (see below); a measure only one screen uses stays private there.
- Colours, words and drawables live in resources. No user-visible text in code.
- Packages by feature: home, browse, search, documents, similar, collections,
  cleanup, apps, ops, preview, view, design, core.
- No layers for their own sake: no DI, base classes, or interfaces with a single implementation.
- Nothing on the main thread that reads storage, and no allocation while drawing.

## Design

One look, decided in `design/` and the two `colors.xml`. A later change of look is made there.

- **Colour:** named by its job (`background`, `surface`, `surface_high`, `ink`, `ink_soft`,
  `accent`, `selected`, `line`, `danger`, one per storage type), dark and light alike. The dark
  theme is deep navy with an ice-blue accent, not grey. Viewers are always dark (`viewer_*`).
- **Type:** the system font. `TextStyle.kt` is the stylesheet: size, face, colour and line height
  for each kind of words. Views take one with `style()`, sheets with `sheetText()`, canvas drawing
  with `textPaint()`. Layout files set no text looks; code styles their views after inflating.
- **Measures:** sizes in `Style`, spacing in `Space` and `Frame`, corners in `Radius` (`Shape.kt`),
  movement in `Motion`. Surfaces are flat: rounded fills and hairlines, no shadow or blur.
- **Parts:** screens are composed of these and draw no look of their own: top bar (`TitleView`,
  `SectionHeader`), `ListRow`, `GroupCard`, `ChipCard`, chips, `textButton`, `ChoiceButtons`,
  `ActionRow` (the floating bar of a selection), sheets (`Sheets`), `Message`, `Switch`,
  `StorageBar`, `SelectionMark`, `TypeArt`. File rows and grid cells are `browse/FileRow`, the
  search bar `search/SearchBar`, empty and error states `browse/EmptyState`.
- Headers, one style a level: a screen's title (`SCREEN_TITLE`), a sheet's (`SHEET_TITLE`), a
  section's on a page (`SECTION`), in a list or sheet (`GROUP`), the name a sheet is about
  (`SUBJECT`, or `SUBJECT_LARGE` with a large picture).
- In the folder list, marks of rows picked next to each other are joined by a thread, which
  nothing else draws; a picked row is filled from edge to edge. Sliding down the marks picks a range; anywhere else the list scrolls.
- Nothing moves on its own. Home is complete in its first frame and nothing on it shifts.
- A chip is as large selected as not, and nothing beside it moves.
- A message leaves after 2.5 s, one with something to press after 5 s, longer where
  accessibility settings ask; a tap or a swipe sends it away. A failure stays until it is.
- The lightning is the storage bar's break and the head of a running operation's wire
  (`design/Arc.kt`); it moves only as the numbers do.
- `DesignRulesTest` fails on a colour, typeface, text size, radius or `dp()` number written in
  code outside `design/`, and on a colour written in a layout. `ColorResourcesTest` checks that
  both themes have every colour and that words stand out from their grounds.

## Safety

- The bin is `.blitz-recycle-bin`. One under its old name, `.bolt-recycle-bin`, takes the new name
  by one rename when first needed; where that can't be, it is still listed and restored from.
- Delete moves to the recycle bin and offers undo. Only deleting from the bin is permanent, and
  that always asks first. Nothing is ever deleted automatically.
- Nothing is overwritten silently: a name clash asks, and a replaced file goes to the bin.
- Merging folders removes nothing that was at the destination; a replaced file goes to the bin.
  A file never replaces a folder or a link, nor they a file: both are kept.
- Undo of a move or rename moves back only the same item (identity, and for a file its size and
  time), never over another. A move that could replace or merge, or that crossed storages, has none.
- Copy writes to a temporary name, then renames.
- Every operation checks the real disk, never the index.
- A move across volumes deletes the source only after the copy is complete and verified.
- Never follow symlinks during recursive delete.
- Each card or drive has its own bin, so deleting there never copies across volumes.
- Nothing in an archive can be written outside the folder it is extracted to.
- RAR and 7z are read by Rust crates (`rars`, `sevenz-rust2`), so hostile files meet no C code.
  A dictionary over 256 MB is refused. 7z files packed with Deflate, BZip2 or Zstandard are not
  read.
- Files count as duplicates only when all their bytes are the same.
