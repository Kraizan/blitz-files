# compare

Times Blitz Files (`blitz`), Samsung My Files (`samsung`) and Files by Google (`google`) on a
connected phone, with the same clock, stop rule and input injection for each.

    ./run.sh -t searchFile,searchFolder --cool 36.5          # the two search tests, 12 rounds
    ./run.sh -t searchFile,searchFolder -r 2                  # short trial
    ./run.sh -t searchFile -r 1 --expect nosuchname.txt     # must fail: no such file
    ./run.sh --cool 36.5                                      # everything
    ./run.sh -a blitz,samsung -t scroll -r 10

The phone must be awake and unlocked, with the fixtures of `make_fixtures.sh`: `/sdcard/BlitzBench`
for the folder, start and scroll tests, `/sdcard/Documents/BlitzSearchTest` for the search tests.
The search tests also need `ffmpeg` and `ffprobe` on the Mac. `run.sh` builds and installs one test
APK and removes it on exit, including after a failure or Ctrl-C, then checks that the app list is as
before. It changes no setting and never taps a dialog. It does force-stop the three apps.
`ANDROID_SERIAL` names the phone (needed only with more than one connected) and `ADB` the adb to use.
Java is found as Gradle finds it, from `JAVA_HOME` or `PATH`.

**The screen recordings.** The search tests record the screen, and the other apps' screens can show
their owner's files. A recording exists only for its own run: it is written to `/data/local/tmp` on
the phone (not shared storage), pulled into a temporary folder, read only inside the rectangle of the
test file's row, and deleted from both places, also after a failure or Ctrl-C. Nobody needs to open
one; do not change the script to keep them. No text read from a screen is reported, only the script's
own file names and row counts.

Output is in `results/`: `raw-*.csv` (every sample, failures included) and `summary-*.txt`.

`make_fixtures.sh` creates the test files in `/sdcard/BlitzBench`: `flat10k` with exactly 10,000 small
files whose names are hard to sort (numbers, mixed case, accents, emoji), and `tree` with about 50,000
files in nested folders. `--clean` removes them, `--help` shows the options.

`make_fixtures.sh --search` creates the search test set in `/sdcard/Documents/BlitzSearchTest`: 72 small
`.txt` and `.pdf` files and 72 folders holding one file each, every name a made-up word unlike the others that
occurs nowhere else, so a query has one possible hit. No `.nomedia`, pictures or audio. It waits until
MediaStore lists every one of them, and `run.sh` checks that again before timing. A folder of that name
that lacks the script's marker file is never touched. `--search --clean` removes the set. Both need
macOS and `adb`; neither writes anywhere else on shared storage (besides a temporary archive in
`/data/local/tmp`).

## Two clocks

| tests | clock | time ends when |
|---|---|---|
| `searchFile`, `searchFolder` | **screen** (a screen recording) | the row is on the screen |
| `coldStart`, `openFolder10k`, `openFolder50` | **accessibility** | the text is in the accessibility tree |

**Times from the two clocks cannot be compared with each other.** `scroll` reports frame figures, not
a time. The `clock` column of the raw results says which was used.

| test | input | stops at |
|---|---|---|
| `coldStart` | `am start -W` after a force-stop | "Internal storage" on the home screen (Blitz Files and Google: it may be below the fold). Also `TotalTime` |
| `openFolder10k` | tap `flat10k` in a restarted app; again after Back (`_revisit`) | a `Folder N` or `file_N.ext` row |
| `openFolder50` | tap `tree/group_0/set_0/invoice_0` | a `word_N.ext` file row |
| `searchFile` | a whole file name of the search set, set in a restarted app | its row on screen |
| `searchFolder` | a whole folder name of the search set, the same way | its row on screen |
| `scroll` | 6 identical swipes in flat10k | `dumpsys gfxinfo` frame figures |

## The screen clock

The same for every app. The app is restarted and its search field opened. `screenrecord` starts; a
second later the device's `elapsedRealtimeNanos` is read and the whole name is set into the field
(`ACTION_SET_TEXT`). Nothing is asked of the app for 3 s. Then accessibility is used once, to get the
rectangle of the row: the child of the result list that holds the name, cut off where the keyboard
begins. The recording stops.

On the Mac, only that rectangle is decoded, averaged down 4 times:

- the **reference** is the row in the last frame;
- a frame **matches** if its mean grey difference from the reference is at most 15 % of the
  reference's own contrast (mean difference from its median grey), and never less than 1.5 levels of
  255 (encoder noise);
- the row is **on screen** at the first frame after the last one that does not match. So a fade counts
  when it is nearly complete, and a row that moves counts from where it settles.

Frame times are the ones `screenrecord` writes into the file for each frame, on the same
`elapsedRealtime` clock as the input (no offset to correct). The frame rate is not assumed to be
constant. A run fails, and is not timed, if the recording has no such times or is not the screen's
size, if the rectangle looked like that before the input, if it was still changing in the last 0.5 s,
or if it has hardly any contrast. `hit` and `miss` in the raw results are how far the matching frame
and the one before it were from the reference, as a part of its contrast.

If the row is not there after 3 s, the run fails; no clock runs, and it is waited for 7 s more. The
reason then says whether it came late or not at all, and `rows_shown` how many rows the result list
holds instead (counted, never read; a list's header counts).

**Error.** A time is when the system composed the first frame holding the row, so the true moment is
up to one frame earlier: 8.3 ms at 120 Hz, 16.7 ms at 60 Hz (`gap_ms`, from the refresh rate at that
run). The panel shows the frame a little after it is composed; that delay is not included and is the
same for every app. Recording the screen costs some CPU and GPU time, for every app.

Check the analysis without a phone: `python3 -I test_frames.py`.

## The accessibility clock

The clock is `elapsedRealtimeNanos`, taken immediately before the touch-up (taps) or before the launch
command (cold start). It stops when a check first finds the expected text, which must have been absent
before the input. A row is found by walking the app's list node; folder tests read only its first
three children. Find-by-text would be cheaper, but returns nothing for Files by Google's rows
(Compose) or Blitz Files' custom-drawn rows.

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

## Also

- Navigation differs: My Files is opened at a folder with its `START_PATH` intent.
- Each app keeps its own sort order, row height and fling.
- Files by Google's search times are to its as-you-type suggestions; no submit is sent.

## Older results

The runs `*-045809` and `*-053843` in `results/` predate the screen clock: their search tests used the
accessibility clock and an earlier test set in `BlitzBench` (with a `.nomedia`, which may have hidden
files from the other apps) and in `BlitzSearchTest` at the top of shared storage. Their search times
cannot be compared with new ones.

## The published runs

All with the screen at 120 Hz. Blitz Files is 0.7.0, the APK of the GitHub release as installed.

| run | apps | tests | rounds |
|---|---|---|---|
| `*-20270102-192109` | Blitz Files | folders and scrolling | 5 |
| `*-20270102-193101` | Samsung My Files, Files by Google | folders and scrolling | 5 |
| `*-20270102-190530` | Blitz Files | app start | 10 |
| `*-20270102-190553` | Blitz Files | search | 5 |
| `*-20261230-235607` | Samsung My Files, Files by Google | app start | 10 |
| `*-20261230-234304` | Samsung My Files, Files by Google | search | 5 |

**Screen.** The phone's motion smoothness was set to adaptive and `min_refresh_rate` to 120 for the runs of
2 January, then both were put back: the pin alone does nothing while the phone is set to 60 Hz.

**Folders and scrolling.** Samsung and Google were run together, interleaved; Blitz Files alone, about ten
minutes before. All used a reduced `BlitzBench`: `flat10k` in full, and of `tree` only the 50 files of
`group_0/set_0/invoice_0`, with the folders beside them and above them present but empty
(`make_fixtures.sh` makes the full set). Files by Google (1.13615) had just been installed again, so it was
compiled first (`cmd package compile -m speed-profile`), as Android does by itself after some days.
Samsung My Files 15.6.03.3: one scroll round failed (the list's rows were gone afterwards), so its
scrolling figure is from 4.

**App start and search.** Only Blitz Files was run on 2 January (`-a blitz`). Its app start now ends at an
"Internal storage" row below the fold. The `BlitzBench` folder and scrolling files were not on the phone
for these two; the search test set was. On 30 December, Files by Google was newly installed and compiled
the same way, and My Files listed the file out of view in 3 of 5 searches: twice below other results, once
behind the keyboard.

`*-20270102-181012` is an earlier run of Blitz Files 0.7.0 at 60 Hz on the full set (43, 45 and 42 ms for
the three folder rows, 0 % janky frames).
