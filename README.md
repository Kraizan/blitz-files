<img src="docs/images/banner.png" alt="Blitz Files: the Android file manager that starts opening a folder before you lift your finger">

**A folder of 10,000 files opens about 6 times faster than in Samsung My Files and 24 times faster than in
Files by Google.**

Blitz Files is a file manager for Android. No ads, no tracking, no internet access, about 2.5 MB.

<p align="center">
  <img src="docs/images/home-dark.png" width="24%" alt="Home screen in the dark theme: what fills the phone, recent files and file types">
  <img src="docs/images/home-light.png" width="24%" alt="The same home screen in the light theme">
  <img src="docs/images/search.png" width="24%" alt="Search results appearing while typing, with the matching letters highlighted">
  <img src="docs/images/pdf.png" width="24%" alt="The built-in PDF viewer">
</p>

## How it compares

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-dark.svg">
  <img src="docs/images/benchmark-light.svg" alt="Bar chart of median times on a Galaxy S24. All values are in the table below.">
</picture>

| | Blitz Files | Samsung My Files | Files by Google |
|---|--:|--:|--:|
| Start the app | **208 ms** | 264 ms | 336 ms |
| Open a folder with 10,000 files | **25 ms** | 145 ms | 599 ms |
| Open it again | **24 ms** | 140 ms | 71 ms |
| Open a small folder | **25 ms** | 80 ms | 82 ms |
| Janky frames while scrolling 10,000 files | **0.22 %** | **0.22 %** | 0.43 % |

| Search | Blitz Files | Samsung My Files | Files by Google |
|---|--:|--:|--:|
| Find a file by its name | **19 ms** | 232 ms | 44 ms |
| Find a folder by its name | **17 ms** | 212 ms | 51 ms |

Median times on a Galaxy S24 at 120 Hz: 5 runs (10 for app start; Samsung's scrolling 4). Blitz Files 0.7.0;
folder tests used a reduced file set; the other apps' start and search times are three days older. My Files
had the file out of view in 3 of 5 file searches, so its time is from 2. [Method and raw data](compare/README.md)

## Features

- Search as you type, forgiving of typos, with filters; also inside PDFs (Android 15, or an updated 12 to 14)
- Opens ZIP, RAR and 7z like folders, with passwords; makes ZIP
- Built-in viewers for photos, PDFs, videos, music and text
- A storage breakdown, and clean-up of duplicates, similar photos, large, old and unused files
- Collections, favourites, and titles read from inside PDFs
- SD cards and USB drives, and a recycle bin with undo
- Dark and light themes

## Install

Download the APK from the [latest release](https://github.com/Kraizan/blitz-files/releases/latest):
`arm64-v8a` for nearly every phone, `armeabi-v7a` for old 32-bit ones. Android 11 or newer.
[What is new](CHANGELOG.md)

## Build

Needs JDK 17+, the Android SDK, NDK 29.0.14206865 and [Rust](https://rustup.rs).

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew :app:installDebug
```

[How it works](docs/DESIGN.md)

## License

[MIT](LICENSE). Some archive test files are
[libarchive's](native/ops/src/archive/testdata/COPYING.libarchive).
