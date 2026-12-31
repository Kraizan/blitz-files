#!/usr/bin/env bash
# Makes a release: ./release.sh patch|minor|major
#
# Raises the version, dates the "Unreleased" part of CHANGELOG.md, commits, tags and pushes.
# GitHub then tests, builds, signs and publishes it (.github/workflows/release.yml).
set -euo pipefail
cd "$(dirname "$0")"
build=app/build.gradle.kts

stop() { echo "$1" >&2; exit 1; }

now=$(sed -n 's/^ *versionName = "\(.*\)"$/\1/p' $build)
code=$(sed -n 's/^ *versionCode = \([0-9]*\)$/\1/p' $build)
IFS=. read -r major minor patch <<< "$now"
case "${1:-}" in
    major) next=$((major + 1)).0.0 ;;
    minor) next=$major.$((minor + 1)).0 ;;
    patch) next=$major.$minor.$((patch + 1)) ;;
    *) stop "Usage: ./release.sh patch|minor|major   (now $now)" ;;
esac

[ "$(git branch --show-current)" = main ] || stop "Switch to main first."
[ -z "$(git status --porcelain)" ] || stop "Commit your changes first."
git fetch -q --tags origin
[ "$(git rev-list --count HEAD..origin/main)" = 0 ] || stop "GitHub has newer commits. Pull first."
git rev-parse -q --verify "refs/tags/v$next" > /dev/null && stop "v$next exists already."
awk '/^## Unreleased/ { on = 1; next } /^## / { on = 0 } on' CHANGELOG.md | grep -q '^- ' ||
    stop "Say what changed under \"## Unreleased\" in CHANGELOG.md first."

# perl, as sed's options differ between macOS and Linux.
perl -pi -e "s/versionCode = $code\$/versionCode = $((code + 1))/; s/versionName = \"\Q$now\E\"/versionName = \"$next\"/" $build
perl -pi -e "s/^## Unreleased\$/## Unreleased\n\n## $next - $(date +%F)/" CHANGELOG.md
git commit -q -m "Blitz Files $next" -- $build CHANGELOG.md
git tag -a "v$next" -m "Blitz Files $next"
git push -q --atomic origin main "v$next"
echo "$now -> $next. GitHub is building it: https://github.com/Kraizan/blitz-files/actions"
