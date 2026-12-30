#!/bin/bash
# Builds the test APK, runs it on the phone and removes it again. See README.md.
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export ADB="${ADB:-adb}"
PKG=app.blitzfiles.compare
APK="$DIR/perf/build/outputs/apk/debug/perf-debug.apk"

APPS=blitz,samsung,google
TESTS=coldStart,openFolder10k,openFolder50,searchFolder,searchFile,scroll
RUNS=""
EXPECT=""
TIMEOUT=30
COOL=""

usage() {
    cat <<USAGE
Usage: ./run.sh [-a apps] [-t tests] [-r runs] [--expect NAME] [--timeout SECONDS] [--cool CELSIUS]
  -a  comma list of $APPS (default: all)
  -t  comma list of $TESTS (default: all)
  -r  runs of each (default: 12 for searchFile and searchFolder, 5 for the rest)
  --expect   search for or wait for this name instead (negative check); not for scroll
  --timeout  seconds to wait for the text (default: $TIMEOUT)
  --cool     first wait up to 5 minutes for the battery to come down to this
USAGE
}

while [[ $# -gt 0 ]]; do
    case $1 in
        -a|--app) APPS="$2"; shift 2 ;;
        -t|--test) TESTS="$2"; shift 2 ;;
        -r|--runs) RUNS="$2"; shift 2 ;;
        --expect) EXPECT="$2"; shift 2 ;;
        --timeout) TIMEOUT="$2"; shift 2 ;;
        --cool) COOL="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done
# These reach a shell on the phone, so only known words and plain names pass.
for a in ${APPS//,/ }; do [[ $a =~ ^(blitz|samsung|google)$ ]] || { echo "unknown app: $a" >&2; exit 2; }; done
for t in ${TESTS//,/ }; do
    [[ $t =~ ^(coldStart|openFolder10k|openFolder50|searchFolder|searchFile|scroll)$ ]] || { echo "unknown test: $t" >&2; exit 2; }
done
[[ $RUNS =~ ^([1-9][0-9]*)?$ && $TIMEOUT =~ ^[0-9]+$ ]] || { echo "runs and timeout are numbers" >&2; exit 2; }
[[ -z $COOL || $COOL =~ ^[0-9]+(\.[0-9]+)?$ ]] || { echo "--cool takes a temperature" >&2; exit 2; }
[[ -z $EXPECT || $EXPECT =~ ^[A-Za-z0-9._-]+$ ]] || { echo "--expect takes a plain file name" >&2; exit 2; }
SCREEN=""  # set when a test is timed from a screen recording
[[ ,$TESTS, == *,searchF* ]] && SCREEN=1
if [[ -n $SCREEN ]]; then
    command -v ffmpeg >/dev/null && command -v ffprobe >/dev/null ||
        { echo "the search tests need ffmpeg and ffprobe on the PATH" >&2; exit 1; }
fi

# The phone: ANDROID_SERIAL, or else the only one connected.
if [[ -z ${ANDROID_SERIAL:-} ]]; then
    ANDROID_SERIAL="$("$ADB" devices | awk 'NR > 1 && $2 == "device" { print $1 }')"
    [[ -n $ANDROID_SERIAL && $ANDROID_SERIAL != *$'\n'* ]] ||
        { echo "connect exactly one phone, or set ANDROID_SERIAL to the one to use" >&2; exit 1; }
fi
export ANDROID_SERIAL
"$ADB" get-state >/dev/null || { echo "the phone named by ANDROID_SERIAL was not found" >&2; exit 1; }
packages() { "$ADB" shell pm list packages --user 0 | sort; }
installed() { packages | grep -qx "package:$PKG"; }

echo "Building..."
# Gradle looks for the Android SDK in this folder, not in the one above
[[ -n ${ANDROID_HOME:-} || -f "$DIR/local.properties" ]] || cp "$DIR/../local.properties" "$DIR/"
"$DIR/../gradlew" -p "$DIR" perf:assembleDebug -q

# Recordings of the screen are only ever in here (and in one file on the phone), and only briefly.
mkdir -p "${CLAUDE_JOB_DIR:+$CLAUDE_JOB_DIR/tmp}" 2>/dev/null || true
WORK="$(mktemp -d "${CLAUDE_JOB_DIR:+$CLAUDE_JOB_DIR/tmp/}compare-rec.XXXXXX" 2>/dev/null || mktemp -d)"
BEFORE="$(packages | grep -vx "package:$PKG")"
cleanup() {
    status=$?
    trap - EXIT
    trap '' INT TERM
    echo "Removing the test APK..."
    "$ADB" shell am force-stop --user 0 $PKG || true
    rm -rf "$WORK"
    if [[ -n $SCREEN ]]; then
        # Only our own recording matches; one the phone's owner started is left alone.
        "$ADB" shell "p=\$(pidof screenrecord) && kill -2 \$p; sleep 1; rm -f /data/local/tmp/blitz-compare-rec.mp4" ||
            echo "WARNING: check that /data/local/tmp/blitz-compare-rec.mp4 is gone from the phone" >&2
    fi
    "$ADB" uninstall $PKG >/dev/null 2>&1 || true
    if installed; then
        echo "WARNING: $PKG is still installed; run: adb uninstall $PKG" >&2
        status=1
    elif [[ "$(packages)" == "$BEFORE" ]]; then
        echo "Test APK gone; app list unchanged ($(wc -l <<<"$BEFORE" | tr -d ' ') packages)."
    else
        echo "WARNING: the app list differs from before the run" >&2
        status=1
    fi
    exit $status
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

"$ADB" install -r --user 0 "$APK" >/dev/null
mkdir -p "$DIR/results"
python3 -I "$DIR/bench.py" "$DIR/results" "$APPS" "$TESTS" "$RUNS" "$TIMEOUT" "$EXPECT" "$COOL" "$WORK"
