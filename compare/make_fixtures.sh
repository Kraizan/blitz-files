#!/bin/bash
set -euo pipefail

ADB="${ADB:-adb}"
DEVICE_SERIAL="${ANDROID_SERIAL:-}"
CLEAN_ONLY=false
YES_FLAG=false
FLAT_DIRS=20

show_help() {
  cat <<'EOF'
Usage: make_fixtures.sh [OPTIONS] [tree_count]

Create deterministic test fixtures under /sdcard/BlitzBench/ on Android device.

OPTIONS:
  -s SERIAL       Specify device serial (default: single connected device)
  --clean         Remove /sdcard/BlitzBench and exit
  --yes           Skip confirmation for --clean
  --help          Show this message

FIXTURES:
  flat10k/        Exactly 10,000 entries (20 folders, the rest small files) with mixed extensions and names
  tree/           Nested folders with exactly 50,000 files (adjustable)
  .nomedia        Marks directory to exclude from gallery

Filenames are deterministic: each run produces identical fixtures.
EOF
}

adb_cmd() {
  if [[ -n "$DEVICE_SERIAL" ]]; then
    "$ADB" -s "$DEVICE_SERIAL" "$@"
  else
    "$ADB" "$@"
  fi
}

check_device() {
  local devices
  if [[ -n "$DEVICE_SERIAL" ]]; then
    if ! adb_cmd get-state >/dev/null 2>&1; then
      echo "Error: device $DEVICE_SERIAL not found" >&2
      exit 1
    fi
  else
    devices=$("$ADB" devices -l | grep " device " | wc -l)
    if [[ $devices -eq 0 ]]; then
      echo "Error: no Android device connected" >&2
      exit 1
    fi
    if [[ $devices -gt 1 ]]; then
      echo "Error: more than one device connected; use -s SERIAL" >&2
      exit 1
    fi
  fi
}

clean_fixtures() {
  if ! $YES_FLAG; then
    read -p "Remove /sdcard/BlitzBench? (y/n) " -r
    if [[ ! $REPLY =~ ^[Yy]$ ]]; then
      echo "Cancelled."
      exit 0
    fi
  fi
  echo "Removing /sdcard/BlitzBench..."
  adb_cmd shell "rm -rf /sdcard/BlitzBench" 2>&1 || true
  sleep 1
  echo "Done."
  exit 0
}

generate_fixtures() {
  local tmpdir="$1"
  local tree_count="$2"

  mkdir -p "$tmpdir/flat10k" "$tmpdir/tree"

  # flat10k: exactly 10,000 files with deterministic names
  local extensions=(txt json md csv log xml html css js dat)

  # Special test names for sorting
  local special=(
    ".hidden"
    "file10"
    "file2"
    "File_UPPER"
    "file with spaces"
    "file  double_space"
    "CAPS_AND_numbers_123"
    "café"
    "naïve"
    "🚀_rocket"
    "⭐_star"
    "dotfile.backup"
  )

  for name in "${special[@]}"; do
    echo "content" > "$tmpdir/flat10k/$name"
  done

  local remaining=$((10000 - ${#special[@]} - FLAT_DIRS))
  for i in $(seq 1 $remaining); do
    local ext_idx=$((i % ${#extensions[@]}))
    local ext="${extensions[$ext_idx]}"
    printf "file content %d\n" "$i" > "$tmpdir/flat10k/file_$i.$ext"
  done

  # Subfolders, so folders-first sorting is exercised
  for i in $(seq 1 $FLAT_DIRS); do
    mkdir "$tmpdir/flat10k/Folder $i"
  done

  # tree: 50 files per folder, folders nested three deep (a/b/c)
  local words=(invoice Statement holiday report ticket Notes scan receipt project photo)
  local exts=(pdf jpg txt docx mp4)
  local n=0 dir_num dir
  while [[ $n -lt $tree_count ]]; do
    dir_num=$((n / 50))
    dir="$tmpdir/tree/group_$((dir_num / 100))/set_$((dir_num / 10 % 10))/${words[$((dir_num % 10))]}_$dir_num"
    [[ $((n % 50)) -eq 0 ]] && mkdir -p "$dir"
    echo "$n" > "$dir/${words[$((n % 10))]}_$n.${exts[$((n / 10 % 5))]}"
    n=$((n + 1))
  done

  # .nomedia at root
  touch "$tmpdir/.nomedia"
}

main() {
  tree_count=50000
  while [[ $# -gt 0 ]]; do
    case "$1" in
      -s)
        DEVICE_SERIAL="$2"
        shift 2
        ;;
      --clean)
        CLEAN_ONLY=true
        shift
        ;;
      --yes)
        YES_FLAG=true
        shift
        ;;
      --help)
        show_help
        exit 0
        ;;
      -*)
        echo "Unknown option: $1" >&2
        show_help
        exit 1
        ;;
      *)
        tree_count="$1"
        shift
        ;;
    esac
  done

  check_device

  if $CLEAN_ONLY; then
    clean_fixtures
  fi

  local tmpdir
  tmpdir=$(mktemp -d)
  trap "rm -rf '$tmpdir'" EXIT

  echo "Generating fixtures..."
  generate_fixtures "$tmpdir" "$tree_count"

  local flat_count tree_count_actual
  flat_count=$(ls -A "$tmpdir/flat10k" | wc -l | xargs)
  tree_count_actual=$(find "$tmpdir/tree" -type f 2>/dev/null | wc -l | xargs)

  echo "Local counts: flat10k=$flat_count, tree=$tree_count_actual"
  if [[ "$flat_count" != 10000 ]] || [[ "$tree_count_actual" != "$tree_count" ]]; then
    echo "Error: generated counts are wrong (expected flat10k=10000 tree=$tree_count)" >&2
    exit 1
  fi

  # Remove old fixtures first
  echo "Clearing old fixtures on device..."
  adb_cmd shell "rm -rf /sdcard/BlitzBench" 2>&1 || true
  sleep 1

  # Create tar without AppleDouble files (use tar -s to strip directory prefix)
  echo "Creating tarball..."
  cd "$tmpdir"

  # Use environment to prevent tar from adding ._* files
  COPYFILE_DISABLE=1 tar -cf BlitzBench.tar \
    flat10k/ tree/ .nomedia 2>/dev/null || tar -cf BlitzBench.tar flat10k/ tree/ .nomedia
  cd - > /dev/null

  echo "Pushing to device..."
  adb_cmd push "$tmpdir/BlitzBench.tar" /data/local/tmp/BlitzBench.tar

  echo "Extracting on device..."
  adb_cmd shell "mkdir -p /sdcard/BlitzBench && cd /sdcard/BlitzBench && tar -xf /data/local/tmp/BlitzBench.tar && rm -f /data/local/tmp/BlitzBench.tar"

  sleep 2

  # Clean up any ._* files that may have been created
  adb_cmd shell "find /sdcard/BlitzBench -name '._*' -type f -delete" 2>&1 || true

  echo "Verifying on device..."
  local device_flat_count device_tree_count
  device_flat_count=$(adb_cmd shell "ls -A /sdcard/BlitzBench/flat10k | wc -l" | xargs)
  device_tree_count=$(adb_cmd shell "find /sdcard/BlitzBench/tree -type f 2>/dev/null | wc -l" | xargs)

  echo "Device counts: flat10k=$device_flat_count, tree=$device_tree_count"

  if [[ "$device_flat_count" != "$flat_count" ]] || [[ "$device_tree_count" != "$tree_count_actual" ]]; then
    echo "Error: count mismatch (expected flat10k=$flat_count tree=$tree_count_actual)" >&2
    exit 1
  fi

  echo "Done."
}

main "$@"
