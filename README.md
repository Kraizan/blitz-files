<img src="docs/images/banner.png" alt="Blitz Files: the Android file manager that starts opening a folder before you lift your finger">

Blitz Files is a file manager for Android, built around one question: **how fast can a phone show you
your files?** It opens a folder with 10,000 files in about 39 ms, searches as you type, previews photos,
PDFs, videos, music and text, and fits in a 1.7 MB APK. It has no ads and no tracking, and it can't
access the internet.

- [How fast is it?](#how-fast-is-it)
- [How it got fast](#how-it-got-fast)
- [What it does](#what-it-does)
- [How your files stay safe](#how-your-files-stay-safe)
- [Build it](#build-it)
- [Measure it yourself](#measure-it-yourself)

<!-- screenshots -->

## How fast is it?

Three apps on the same phone, with the same files, the same taps and the same stopwatch.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-dark.svg">
  <img src="docs/images/benchmark-light.svg" alt="Bar chart of median times on a Galaxy S24. All values are in the table below.">
</picture>

| Median of 5 runs | Blitz Files | Samsung My Files | Files by Google |
|---|--:|--:|--:|
| Start the app | **261 ms** | 318 ms | 420 ms |
| Open a folder with 10,000 files | **39 ms** | 175 ms | 760 ms |
| Open the same folder again | **37 ms** | 170 ms | 150 ms |
| Open a small folder | **39 ms** | 143 ms | 179 ms |
| Find a file by its name | 29 ms | 624 ms ¹ | 68 ms ² |
| Find a folder by its name | **50 ms** | 799 ms | not found ³ |

Scrolling through the 10,000 files:

| Median of 5 runs | Blitz Files | Samsung My Files | Files by Google |
|---|--:|--:|--:|
| Janky frames | **0 %** | 0.43 % | 0.87 % |
| Slowest 1 % of frames take at least | **5 ms** | 20 ms | 26 ms |

¹ Median of 3 runs. The other 2 timed out without showing the file.<br>
² Too close to call: the difference is smaller than the measurement error.<br>
³ Files by Google returned no folder from the test set.

### Read these numbers with care

- **They come from an early build** (30 December 2026), before the current design and the built-in viewers.
  The comparison hasn't been repeated since. The app's own timers are checked on newer builds, and are
  listed below.
- **The error is not small.** The stopwatch watches the screen through Android's accessibility service.
  A time was typically uncertain by about 40 ms, and by up to 368 ms for the slowest searches. The large
  gaps are real; small ones mean little.
- **Blitz has a head start on folders.** It starts loading when your finger touches the screen, but the
  stopwatch starts when the finger lifts, 40 ms later in this test. A real tap gives the same kind of
  head start.
- **One phone:** a Samsung Galaxy S24. Other phones will give other numbers.

Every sample, failures included, is in [`compare/results`](compare/results). Blitz Files is called `bolt`
there, its name at the time. The method is described in [`compare/README.md`](compare/README.md).

### The current version

Version 0.2.2, timed by the app itself on the same phone. These clocks start and stop at different
moments from the ones above, so the two sets **can't be compared with each other**.

| | Median | Range |
|---|--:|--:|
| Process start to first complete home screen (12 starts) | 58 ms | 51–118 ms |
| Tap to folder on screen (9 folders) | 19 ms | 16–25 ms |

The viewers were timed when they were built, in a test build:

| | |
|---|--:|
| Photo: first picture | 11–13 ms |
| Photo: 12 megapixels, fully sharp | 65 ms |
| PDF: first page, fully sharp | 250–290 ms |
| Video: first frame | about 250 ms |
| Text: first lines of a 200 MB log | 55 ms |

## How it got fast

The first version read a folder from storage each time you opened it. In Rust, with a fast system call,
the 10,000-file folder still took **424 ms** ([2 runs](compare/results/summary-20261230-045809.txt)),
slower than My Files. The language wasn't the problem: waiting for Android's storage layer was.
Everything below follows from that. The same test now takes **39 ms**.

```mermaid
flowchart LR
    A([Finger down]) --> B[Look the folder up<br>in the index]
    B --> C[Prepare the first<br>20 rows]
    C --> D([Finger up])
    D --> E[Show the folder]
    E --> F[Read real storage<br>in the background]
    F --> G[Apply only<br>what changed]
```

### 1. Don't wait for storage

Blitz keeps an index of every file and folder name in one flat file, mapped straight into memory. Folders
open from it at once. Real storage is read right after, and only differences are applied, so a folder
corrects itself if the index was out of date. Copying, moving and deleting never trust the index: they
always check the real disk.

### 2. Start before the tap is finished

A tap counts when the finger lifts, but the app knows where it's going as soon as the finger lands. Blitz
uses that time to look up the folder and lay out the text of its first rows. If you were only starting to
scroll, the work is thrown away.

### 3. Do less for each file

- Folders are read with `getdents64` and a 256 KB buffer. Size and date are not asked for, because each
  such question is another trip to storage. They're loaded later, for the rows you can see.
- A listing crosses from Rust to Kotlin as **one packed block of bytes**, already sorted. No object is
  created for each file, so 10,000 files don't mean 10,000 objects to clean up.
- When a sort needs every size or date, 8 threads fetch them, and the answers are kept.

### 4. Draw simply

Each row is a single view that draws its own text and icon. The text of about 70 rows,
most of them ahead of where you're scrolling, is laid out on another thread. Blitz also asks for the screen's highest refresh rate while you touch it, and lets
go a second later to save battery.

### 5. Search is a scan, not a query

All names sit next to each other in memory, already in lower case. A search walks straight through them,
split over up to 4 threads. There is no database. Each letter you type may hold its frame for up to 8 ms, so
results often appear together with the letter.

### 6. Start with almost nothing

- Plain Android views. No Compose, AppCompat, Material library or dependency injection.
- The last known storage numbers are saved, so home is complete in its first frame. The font, settings and
  text are prepared off the main thread. Everything else waits until home is on screen.
- A baseline profile tells Android which code to compile ahead of time.
- The music player is only loaded when you first play a song.

### 7. Previews and viewers

- Quick and slow previews have separate threads, so one large video can't hold up a page of photos.
- First pages of PDFs are kept in a 30 MB cache on disk.
- In the photo viewer, the next and previous photo are already decoded. Zooming loads 512-pixel tiles, not
  the whole picture at full size.
- PDFs are drawn in a separate, isolated process. A broken PDF can't take the app down.
- Text files are read piece by piece, so a 200 MB log opens like a small note.

### What didn't help

- **Rust alone.** See above: 424 ms.
- **Removing the splash screen.** App start took 249 ms without it and 254 ms with it, which is no difference.
- **Making everything faster than one frame.** The test phone's screen refreshes 60 times a second, so a
  folder often waits longer for the next refresh than for our code.

## What it does

- **Home** shows what fills your phone as a map: the more space a type takes, the bigger its block.
- **Search** by name across all storage, with filters for type, such as PDFs and photos together.
- **View** photos, PDFs, videos, music and text without leaving the app. "Open with" is always one tap away.
- **Organise:** copy, move, rename, share, sort, list or grid, and select many files by dragging.
- **Recent files**, with a filter for downloads, photos, documents and videos.
- **Recycle bin** with undo.
- Dark and light themes.

Not included: cloud storage, network drives, opening ZIP archives, and SD cards or USB drives.

## How your files stay safe

- Delete moves files to the recycle bin and offers undo. Only deleting from the bin is final, and that
  always asks first. The bin is never emptied for you.
- Nothing is overwritten silently. A name that exists already asks, and a replaced file goes to the bin.
- Copies are written under a temporary name and renamed when complete, so half a file never looks finished.
- The app has no internet permission. Your files and searches can't leave the phone through it.

The file operations have their own test suite, including one that kills a working process again and again
and then checks that no file was lost: [`native/ops/tests`](native/ops/tests).

### Permissions

| Permission | Why |
|---|---|
| All files access | To show and manage your files |
| Notifications | Progress of long copies |
| Foreground service | To finish a copy after you leave the app |

## Build it

You need a JDK (17 or newer), the Android SDK (platform 36, build-tools 37.0.0), NDK 29.0.14206865, and Rust
through [rustup](https://rustup.rs). Gradle comes with the project. The app runs on Android 11 and newer.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
echo "sdk.dir=$ANDROID_HOME" > local.properties

./gradlew :app:assembleRelease
```

Without the project's signing key, this gives an unsigned APK: sign it with your own key to install it. To
try the app quickly, use `./gradlew :app:installDebug`. Debug builds are noticeably slower, so don't
measure them.

Run the tests, no phone needed:

```sh
./gradlew :app:testDebugUnitTest
(cd native && cargo test --workspace && cargo test -p blitz-ops --features force-fallback)
```

To test copying and deleting on your own phone, build with `-PtestRoot=<folder>`. That build is a separate
app that can only touch that one folder.

### Where things are

| | |
|---|---|
| [`app/`](app) | The app, in Kotlin |
| [`native/core`](native/core) | Rust: listing, sorting, index, search, text files |
| [`native/ops`](native/ops) | Rust: copy, move, delete, recycle bin |
| [`compare/`](compare) | The stopwatch for all three apps, its test files and results |
| [`docs/DESIGN.md`](docs/DESIGN.md) | Technical decisions and their reasons |

## Measure it yourself

Connect a phone with all three apps installed, unlock it, and create the test files. They go in a folder of
their own.

```sh
compare/make_fixtures.sh      # 10,000 files in one folder, about 50,000 in a tree
compare/run.sh --cool 36.5    # 5 rounds; waits until the phone has cooled down
compare/make_fixtures.sh --clean
```

The search test needs 40 extra files, described in [`compare/README.md`](compare/README.md). The script
opens none of your files and changes no settings, but it does close and restart the three apps.

## Credits

- Headline font: [Dela Gothic One](https://github.com/syakuzen/DelaGothic), under the
  [SIL Open Font License](app/src/main/res/raw/ofl_dela.txt).
- Music playback: [AndroidX Media3](https://github.com/androidx/media).

Samsung My Files and Files by Google are products of their owners. This project isn't connected to either.
