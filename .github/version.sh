#!/usr/bin/env bash
# Checks that tag $1 is the version in the build file and has an entry in CHANGELOG.md, and writes
# that entry to notes.md.
set -euo pipefail
version=${1#v}
built=$(sed -n 's/^ *versionName = "\(.*\)"$/\1/p' app/build.gradle.kts)
if [ "$built" != "$version" ]; then
    echo "The tag says $version and app/build.gradle.kts says $built." >&2
    exit 1
fi
awk -v head="## $version " 'index($0 " ", head) == 1 { on = 1; next } /^## / { on = 0 } on' CHANGELOG.md > notes.md
if ! grep -q '^- ' notes.md; then
    echo "CHANGELOG.md has nothing for $version." >&2
    exit 1
fi
