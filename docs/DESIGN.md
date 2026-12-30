# Blitz Files

A file manager for Android whose reason to exist is speed. v1 wins on browse and search.

## v1 scope

In: home screen, browse, search by name and folder, thumbnails, open, share, select, copy, move,
rename, new folder, sort, recycle bin with undo, storage overview.

Added in 0.3.0: similar names in search, ZIP files, free up space (duplicates, large files, old
downloads, APK files), favourites, SD cards and USB drives.

Later: grouped results (such as statements by month), folder sizes, text inside photos and PDFs.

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
| Release APK | < 2 MB |

Never claim a number that has not been measured on a real device.

## Decisions

- Kotlin + Android Views + RecyclerView. No Compose, AppCompat, Material library, DI
  framework or Room: each adds startup work or APK size.
- Rust native core through JNI for directory listing, sorting, indexing and search. Chosen
  over C++ for memory safety at equal speed. `unsafe` is confined to the JNI, syscall and
  mmap modules. Panics are caught at the JNI boundary and returned as errors.
- Built with cargo for arm64-v8a and x86_64. Few crates: each one costs size and trust.
- Blood was considered and deferred: pre-alpha, known ownership-checker gaps, arm64 only.
  After v1 works, port indexSearch alone and compare the two on the phone.
- minSdk 30, so there is exactly one storage permission model (All files access).
  targetSdk 36 (Google Play minimum since 2026-08-31).
- No INTERNET permission, analytics or ads, so no cloud or network storage.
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

Later additions, all in the Kotlin `Native*` files: indexList (a folder from the index), sortListing,
indexSearchFiltered, indexDates and indexCancel; and the file operations: jobStart, jobProgress,
jobCancel and jobEnd around copy, moveTo, trash, restore, restoreTo and deleteForever, plus rename,
createDir, listTrash and listLeftovers. Operations return a report with a result per item.

## Index

- Folders open from the index first; the disk is read afterwards and any difference is applied.

- Flat arrays: name arena, name offsets, parent id, type, plus mtime per directory.
- Search is a case-folded linear substring scan of the arena, split across cores.
- Persisted to one file and mmapped at launch, so search works before any rescan.
- Refresh stats each known directory and re-reads only those whose mtime changed.
- The cache is disposable: on bad magic, version or bounds, delete it and rebuild.

## Known platform limits

- `/storage/emulated/0` goes through FUSE, which dominates listing cost. Batch and avoid stats.
- `Android/data` and `Android/obb` are not readable on Android 11+, even with All files access.

## Code rules

- One class, one job. The Activity holds only what must be in an Activity.
- One place per fact: storage folders, file types, type bits and result codes are each defined once
  per language, and a test fails when Kotlin and Rust differ.
- No bare numbers for looks, times or limits. A name says what the value is for. Shared values live
  in `Space`, `Frame` and `Style`; a value only one component uses stays private there.
- Colours, words and drawables live in resources. No user-visible text in code.
- Packages by feature: home, browse, search, ops, preview, view, design, core.
- No layers for their own sake: no DI, base classes, or interfaces with a single implementation.
- Nothing on the main thread that reads storage, and no allocation while drawing.

## Safety

- The bin is `.blitz-recycle-bin`. One under its old name, `.bolt-recycle-bin`, takes the new name
  by one rename when first needed; where that can't be, it is still listed and restored from.
- Delete moves to the recycle bin and offers undo. Only deleting from the bin is permanent, and
  that always asks first. Nothing is ever deleted automatically.
- Nothing is overwritten silently: a name clash asks, and a replaced file goes to the bin.
- Copy writes to a temporary name, then renames.
- Every operation checks the real disk, never the index.
- A move across volumes deletes the source only after the copy is complete and verified.
- Never follow symlinks during recursive delete.
- Each card or drive has its own bin, so deleting there never copies across volumes.
- Nothing in a ZIP can be written outside the folder it is extracted to.
- Files count as duplicates only when all their bytes are the same.
