#!/bin/bash
set -euo pipefail

ADB="${ADB:-adb}"
DEVICE_SERIAL="${ANDROID_SERIAL:-}"
CLEAN_ONLY=false
YES_FLAG=false
FLAT_DIRS=20
SEARCH_SET=false
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

show_help() {
  cat <<'EOF'
Usage: make_fixtures.sh [OPTIONS] [tree_count]

Create deterministic test fixtures under /sdcard/BlitzBench/ on Android device, or with --search
the search test set in /sdcard/Documents/BlitzSearchTest.

OPTIONS:
  -s SERIAL       Specify device serial (default: single connected device)
  --search        Work on the search test set instead (needs python3)
  --clean         Remove /sdcard/BlitzBench (with --search: the search test set) and exit
  --yes           Skip confirmation for --clean
  --help          Show this message

FIXTURES:
  flat10k/        Exactly 10,000 entries (20 folders, the rest small files) with mixed extensions and names
  tree/           Nested folders with exactly 50,000 files (adjustable)
  .nomedia        Marks directory to exclude from gallery

SEARCH TEST SET (--search):
  72 small .txt/.pdf files and 72 folders of one file each, every name a made-up word. No
  .nomedia, no pictures or audio. A folder of that name without the script's marker is left alone.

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

SEARCH_DIR=/sdcard/Documents/BlitzSearchTest
SEARCH_MARKER=.blitz-search-fixtures
SEARCH_INNER=blitz_dummy.txt

search_names() { python3 -I "$HERE/fixtures.py" "$1"; }

# Stops unless the folder is absent or carries the script's marker. Prints "absent" or "ours".
search_state() {
  local state
  state=$(adb_cmd shell "if [ ! -e $SEARCH_DIR ]; then echo absent; elif [ -f $SEARCH_DIR/$SEARCH_MARKER ]; then echo ours; else echo foreign; fi" | tr -d '\r')
  if [[ "$state" != absent && "$state" != ours ]]; then
    echo "Error: $SEARCH_DIR exists and was not made by this script; nothing was changed" >&2
    exit 1
  fi
  echo "$state"
}

# Removes exactly the names the script makes, then the folder if nothing else is in it.
remove_search_set() {
  local files folders
  files=$(search_names files | tr '\n' ' ')
  folders=$(search_names folders | tr '\n' ' ')
  adb_cmd shell "cd $SEARCH_DIR || exit 1
    rm -f -- $files
    for d in $folders; do rm -f -- \$d/$SEARCH_INNER; [ -d \$d ] && rmdir -- \$d; done
    rm -f -- $SEARCH_MARKER
    cd .. && rmdir BlitzSearchTest" ||
    { echo "Error: $SEARCH_DIR holds something the script did not make; it was kept, without the marker" >&2; exit 1; }
}

clean_search_set() {
  local state
  state=$(search_state)
  if [[ "$state" == absent ]]; then
    echo "There is no search test set."
    exit 0
  fi
  if ! $YES_FLAG; then
    read -p "Remove $SEARCH_DIR? (y/n) " -r
    [[ $REPLY =~ ^[Yy]$ ]] || { echo "Cancelled."; exit 0; }
  fi
  remove_search_set
  echo "Done."
  exit 0
}

make_search_set() {
  local state name n=0
  state=$(search_state)
  [[ "$state" == absent ]] || remove_search_set

  local set_dir="$1/BlitzSearchTest"
  mkdir -p "$set_dir"
  touch "$set_dir/$SEARCH_MARKER"
  for name in $(search_names files); do
    if [[ $name == *.pdf ]]; then
      printf '%%PDF-1.4\n%%%%EOF\n' > "$set_dir/$name"
    else
      echo "dummy" > "$set_dir/$name"
    fi
  done
  for name in $(search_names folders); do
    mkdir "$set_dir/$name"
    echo "dummy" > "$set_dir/$name/$SEARCH_INNER"
  done

  echo "Pushing the search test set..."
  adb_cmd shell "mkdir -p /sdcard/Documents"
  COPYFILE_DISABLE=1 adb_cmd push "$set_dir" /sdcard/Documents/ >/dev/null

  echo "Waiting for MediaStore to index it..."
  local missing
  for n in 1 2 3 4 5 6; do
    if missing=$(search_names missing); then
      echo "MediaStore lists every file and folder of the set."
      return
    fi
    # Asks MediaStore to look again at what it has not listed yet.
    while IFS= read -r name; do
      adb_cmd shell "content call --uri content://media --method scan_file --arg '$name'" </dev/null >/dev/null || true
    done <<<"$missing"
    sleep 5
  done
  echo "Error: MediaStore still lacks $(wc -l <<<"$missing" | tr -d ' ') entries of the set" >&2
  exit 1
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
      --search)
        SEARCH_SET=true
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
  # fixtures.py runs adb itself
  export ADB
  [[ -z "$DEVICE_SERIAL" ]] || export ANDROID_SERIAL="$DEVICE_SERIAL"

  if $SEARCH_SET && $CLEAN_ONLY; then
    clean_search_set
  fi

  if $CLEAN_ONLY; then
    clean_fixtures
  fi

  local tmpdir
  tmpdir=$(mktemp -d)
  trap "rm -rf '$tmpdir'" EXIT

  if $SEARCH_SET; then
    make_search_set "$tmpdir"
    return
  fi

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
