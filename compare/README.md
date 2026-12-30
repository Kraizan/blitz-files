# compare

Times Blitz Files (`blitz`), Samsung My Files (`samsung`) and Files by Google (`google`) on a
connected phone, with the same clock, stop rule and input injection for each.

    ./run.sh --cool 36.5                      # everything an app can do, 5 rounds
    ./run.sh -t openFolder50 -r 5             # one test
    ./run.sh -a blitz,samsung -t searchFile,scroll -r 10
    ./run.sh -t openFolder10k,searchFile -r 1 --expect no_such_file.dat --timeout 10   # must fail

The phone must be awake and unlocked, with the fixtures of `make_fixtures.sh` in
`/sdcard/BlitzBench`, and for `searchFile` the 40 dummy documents in `/sdcard/BlitzSearchTest`
(`zq<word>_paper_<1|2>.<txt|pdf>`). `run.sh` builds and installs one test APK and removes it on
exit, including after a failure or Ctrl-C, then checks that the app list is as before. It opens no
file, writes nothing to shared storage, changes no setting and never taps a dialog. It does
force-stop the three apps. `ANDROID_SERIAL` names the phone (needed only with more than one connected) and
`ADB` the adb to use. Java is found as Gradle finds it, from `JAVA_HOME` or `PATH`.

Output is in `results/`: `raw-*.csv` (every sample, failures included) and `summary-*.txt`.

`make_fixtures.sh` creates the test files in `/sdcard/BlitzBench`: `flat10k` with exactly 10,000 small
files whose names are hard to sort (numbers, mixed case, accents, emoji), and `tree` with about 50,000
files in nested folders. It writes nowhere else on shared storage. `--clean` removes them, `--help` shows
the options. It needs macOS and `adb`.

## What is timed

The clock is `elapsedRealtimeNanos`, taken immediately before the touch-up (taps), before
`ACTION_SET_TEXT` (search) or before the launch command (cold start). It stops when a check first
finds the expected text, which must have been absent before the input.

| test | input | stops at |
|---|---|---|
| `coldStart` | `am start -W` after a force-stop | "Internal storage" on the home screen (Google: it may be below the fold). Also `TotalTime` |
| `openFolder10k` | tap `flat10k` in a restarted app; again after Back (`_revisit`) | a `Folder N` or `file_N.ext` row |
| `openFolder50` | tap `tree/group_0/set_0/invoice_0` | a `word_N.ext` file row |
| `search` | a BlitzBench file name | the row with exactly that name |
| `searchFolder` | a BlitzBench folder name | the row with exactly that name |
| `searchFile` | a BlitzSearchTest file name, a new word each run | the row with exactly that name |
| `scroll` | 6 identical swipes in flat10k | `dumpsys gfxinfo` frame figures, not a time |

A row is found by walking the app's list node; folder tests read only its first three children.
Find-by-text would be cheaper, but returns nothing for Files by Google's rows (Compose) or Blitz
Files' custom-drawn rows.

## Reading the numbers

- `gap_ms` is each timing's error: from the start of the last check that missed to the end of the
  one that hit. An app can only answer a check while its main thread is free. When the very first
  check hits, the gap is the whole time. `check_ms` is what a missed check typically cost; it is
  larger for an app with more views per row.
- **Watching through accessibility slows every app somewhat**, and not necessarily equally.
- A time ends when the text is in the accessibility tree, not when its pixels reach the screen.
- **Blitz Files starts opening a folder when the finger goes down.** The clock starts at touch-up,
  40 ms later, so that head start is not counted. A real tap has the same head start.
- `coldStart` includes starting the `am` command. Files by Google puts up a permission activity
  for a moment on every launch; `am` times that instead of the app, so it has no `TotalTime`.
- Navigation differs: My Files is opened at a folder with its `START_PATH` intent.
- Each app keeps its own sort order, row height and fling.

## Observed on the S24

- My Files and Files by Google return the BlitzSearchTest files but no BlitzBench file. Why is not
  established; `.nomedia` or the folder is a likely cause. Files by Google returned no BlitzBench
  folder either. My Files does return BlitzBench folders. Those combinations are skipped and shown
  as "not possible" (`--try-anyway` runs them).
- Files by Google's `searchFile` time is to its as-you-type suggestion; no submit is sent.
- My Files' `searchFile` can time out: for `zqbirch_paper_2.pdf` and `zqdelta_paper_2.pdf` no row
  with that name was in its on-screen results. Whether it was further down is not established.
- Samsung's and Google's rows cost far more to walk than Blitz Files', so their `gap_ms` is larger
  and the checks probably slow them more.
