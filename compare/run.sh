#!/bin/bash
# Builds the test APK, runs it on the phone and removes it again. See README.md.
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export ADB="${ADB:-adb}"
PKG=app.blitzfiles.compare
APK="$DIR/perf/build/outputs/apk/debug/perf-debug.apk"

APPS=blitz,samsung,google
TESTS=coldStart,openFolder10k,openFolder50,search,searchFolder,searchFile,scroll
RUNS=5
EXPECT=""
TIMEOUT=30
TRY_ANYWAY=""
COOL=""

usage() {
    cat <<USAGE
Usage: ./run.sh [-a apps] [-t tests] [-r runs] [--expect NAME] [--timeout SECONDS] [--try-anyway] [--cool CELSIUS]
  -a  comma list of $APPS (default: all)
  -t  comma list of $TESTS (default: all)
  -r  runs of each (default: $RUNS)
  --expect   wait for this text instead (negative check); not for scroll
  --timeout  seconds to wait for the text (default: $TIMEOUT)
  --try-anyway  also run what an app is known not to be able to do (see bench.py)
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
        --try-anyway) TRY_ANYWAY=1; shift ;;
        --cool) COOL="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done
# These reach a shell on the phone, so only known words and plain names pass.
for a in ${APPS//,/ }; do [[ $a =~ ^(blitz|samsung|google)$ ]] || { echo "unknown app: $a" >&2; exit 2; }; done
for t in ${TESTS//,/ }; do
    [[ $t =~ ^(coldStart|openFolder10k|openFolder50|search|searchFolder|searchFile|scroll)$ ]] || { echo "unknown test: $t" >&2; exit 2; }
done
[[ $RUNS =~ ^[0-9]+$ && $TIMEOUT =~ ^[0-9]+$ ]] || { echo "runs and timeout are numbers" >&2; exit 2; }
[[ -z $COOL || $COOL =~ ^[0-9]+(\.[0-9]+)?$ ]] || { echo "--cool takes a temperature" >&2; exit 2; }
[[ -z $EXPECT || $EXPECT =~ ^[A-Za-z0-9._-]+$ ]] || { echo "--expect takes a plain file name" >&2; exit 2; }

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

BEFORE="$(packages | grep -vx "package:$PKG")"
cleanup() {
    status=$?
    trap - EXIT
    trap '' INT TERM
    echo "Removing the test APK..."
    "$ADB" shell am force-stop --user 0 $PKG || true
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
python3 -I "$DIR/bench.py" "$DIR/results" "$APPS" "$TESTS" "$RUNS" "$TIMEOUT" "$EXPECT" "$TRY_ANYWAY" "$COOL"
