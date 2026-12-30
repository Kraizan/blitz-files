# Tests

On the Mac: `cargo test`, and `cargo test --features force-fallback` for the path taken where
storage rejects the exclusive rename. `CRASH_RUNS=1000 cargo test --test crash -- --nocapture`
kills a working process 1,000 times.

## On a phone

Only dummy files may be written on a phone. The binaries run from `/data/local/tmp` (shared
storage can't execute) and write only in subfolders that they create in
`/sdcard/BlitzBench/ops-test` and remove again; each subfolder is a storage root of its own, with
its recycle bin inside. They take the folder from `BLITZ_TEST_DIR` and refuse to run if it is
missing or resolves to anything else. `tests/refusal.rs` proves the refusal.

Build, from `native/ops`:

```sh
# cargo from rustup on the PATH; ANDROID_HOME set to the SDK.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$(echo "$ANDROID_HOME"/ndk/29.0.14206865/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android30-clang)
OUT=$(mktemp -d /tmp/blitz-ops-phone.XXXXXX)
cargo test --release --no-run --target aarch64-linux-android --message-format=json \
  | python3 -I -c '
import json, shutil, sys
for line in sys.stdin:
    m = json.loads(line)
    if m.get("reason") == "compiler-artifact" and m.get("executable") and m["profile"]["test"]:
        kind = "unit" if m["target"]["kind"] != ["test"] else "it"
        shutil.copy(m["executable"], sys.argv[1] + "/" + kind + "-" + m["target"]["name"])
' "$OUT"
ls "$OUT"
```

`--release` matters only for speed; the unit tests keep their fault injection in either profile.

Push and run:

```sh
BIN=/data/local/tmp/blitz-ops-tests
DIR=/sdcard/BlitzBench/ops-test
adb shell mkdir -p $BIN $DIR
adb push "$OUT"/. $BIN/
adb shell "chmod 755 $BIN/*"
adb shell "cd $BIN && for t in unit-* it-*; do echo == \$t; BLITZ_TEST_DIR=$DIR ./\$t --test-threads=1 --nocapture || echo FAILED \$t; done"
adb shell "cd $BIN && BLITZ_TEST_DIR=$DIR CRASH_RUNS=1000 ./it-crash --nocapture"
```

`unit-bench` has no tests. A test that fails or is killed can leave its subfolder behind in `$DIR`;
look at it before removing anything.

Run one test binary at a time. On a phone `it-attacks`, `it-deep` and the unit tests use a tenth
of the rounds (or levels) and print how many; `BLITZ_TEST_SHRINK=1` gives the full numbers. Each
binary also prints one `RENAME:` line saying whether this storage has the exclusive rename.

The bench writes dummy files, over 1 GB of them, under the same `BLITZ_TEST_DIR` rule, and
removes them:

```sh
cargo build --release --bin bench --target aarch64-linux-android
adb push target/aarch64-linux-android/release/bench $BIN/
adb shell "chmod 755 $BIN/bench && BLITZ_TEST_DIR=$DIR $BIN/bench"
```

## What to expect on shared storage

- Tests that need symlinks, pipes, hard links or permissions print `SKIPPED` and count as passed.
  Read the output for that word: they proved nothing there.
- Not yet run on a phone. Names that shared storage refuses (some tests use unusual bytes) may
  fail in `it-paths` or `it-conflicts`; so may checks of file modes or times in `it-copy`.
- Whether the exclusive rename works depends on the Android version. Where it doesn't, the
  fallback runs by itself; the `force-fallback` feature is not needed.
- `it-attacks` and `it-crash` are the ones that exercise the fallback on the real storage.
- Also worth a look on a phone that uses the fallback: whether placeholders left by
  `it-crash` are cleaned up. That relies on the file's time staying as first reported.
