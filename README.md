<img src="docs/images/banner.png" alt="Blitz Files: the Android file manager that starts opening a folder before you lift your finger">

Blitz Files is a file manager for Android, built to be faster than the one on your phone. No ads, no
tracking, no internet access, and only about 2.5 MB.

<p align="center">
  <img src="docs/images/home-dark.png" width="24%" alt="Home screen in the dark theme: what fills the phone, recent files and file types">
  <img src="docs/images/home-light.png" width="24%" alt="The same home screen in the light theme">
  <img src="docs/images/search.png" width="24%" alt="Search results appearing while typing, with the matching letters highlighted">
  <img src="docs/images/pdf.png" width="24%" alt="The built-in PDF viewer">
</p>

## Get it

Download the APK from the [latest release](https://github.com/Kraizan/blitz-files/releases/latest) and
open it on your phone. Nearly every phone takes `arm64-v8a`; `armeabi-v7a` is for old 32-bit ones.
Needs Android 11 or newer. What is new: [CHANGELOG.md](CHANGELOG.md)

## How it compares

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-dark.svg">
  <img src="docs/images/benchmark-light.svg" alt="Bar chart of median times on a Galaxy S24. All values are in the table below.">
</picture>

| | Blitz Files | Samsung My Files | Files by Google |
|---|--:|--:|--:|
| Start the app | **208 ms** | 264 ms | 336 ms |
| Open a folder with 10,000 files | **43 ms** | 175 ms | 760 ms |
| Open it again | **45 ms** | 170 ms | 150 ms |
| Open a small folder | **42 ms** | 143 ms | 179 ms |
| Janky frames while scrolling 10,000 files | **0 %** | 0.43 % | 0.87 % |

| Search | Blitz Files | Samsung My Files | Files by Google |
|---|--:|--:|--:|
| Find a file by its name | **19 ms** | 232 ms | 44 ms |
| Find a folder by its name | **17 ms** | 212 ms | 51 ms |

Medians on a Samsung Galaxy S24, with the same files and the same input for each app: 5 runs, 10 for app
start. Blitz Files is version 0.7.0, timed on 2 January 2027. The other two apps were not run again; their
times are from 30 December 2026.

App start and search were timed with the screen at 120 Hz, folders and scrolling at 60 Hz, for all three apps.

In 3 of the 5 file searches, My Files listed other results first and the right file was out of view; its
time is from the other 2.

[Method and raw data](compare/README.md)

## Why it's faster

Our first version needed 424 ms for the 10,000-file folder. It now takes 43 ms.

- **It doesn't wait for storage.** Folders open from an index in memory. The real folder is read right
  after, and only what changed is updated.
- **It starts early.** Loading begins when your finger touches the screen, not when it lifts.
- **It does less per file.** A core written in Rust hands over a whole folder as one block of data. Sizes and
  dates are loaded only for the files you can see.
- **Search has no database.** It scans every file name in memory while you type.
- **It stays light.** Plain Android views, no heavy libraries, and home is complete in its first frame.

## What you get

- **What fills your phone:** one bar shows how much each kind of file takes.
- **Search as you type,** with filters you can combine, such as PDFs and photos. Misspelled names are found
  too: "hdfc bnak statment" finds "HDFC Bank-Statement 2026.pdf".
- **ZIP, RAR and 7z files that open like folders.** Extract all or some of the files, with passwords.
  Making archives is for ZIP only.
- **Search inside PDFs,** by the words in them, on Android 15 or a recent update of Android 12 to 14.
- **Names that make sense:** a PDF called "26038388.pdf" also shows the title inside it, and can take it as its name.
- **More like this:** pick a document and see the others like it.
- **Collections:** put files from any folder together, or save a search as one. The files stay where they are.
- **Free up space:** duplicates, similar photos, large and old files, APK files and unused apps in one place.
- **Works with other apps:** share files to Blitz to save them, pick files from it, open files with it.
- **SD cards and USB drives,** each with its own recycle bin, and **favourites** on the home screen.
- **Built-in viewers** for photos, PDFs, videos, music and text. A 200 MB text file shows its first lines in 55 ms.
- **Everything for organising:** copy, move, rename, share, sort, and select many files by dragging.
- **A recycle bin with undo.** Nothing is overwritten without asking.
- **Dark and light themes.**

## Build it

Needs Android 11 or newer to run, and JDK 17+, the Android SDK, NDK 29.0.14206865 and
[Rust](https://rustup.rs) to build.

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew :app:installDebug
```

How it works inside: [docs/DESIGN.md](docs/DESIGN.md)

## Release it

Write what changed under "Unreleased" in [CHANGELOG.md](CHANGELOG.md), commit, then:

```sh
./release.sh minor   # or patch, or major
```

It raises the version and pushes a tag. GitHub tests, builds, signs and publishes the APKs.

## License

[MIT](LICENSE). Some archive test files are
[libarchive's](native/ops/src/archive/testdata/COPYING.libarchive).
