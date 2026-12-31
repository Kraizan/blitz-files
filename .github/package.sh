#!/usr/bin/env bash
# Puts the release APKs of tag $1 in folder $2 under their public names, with their checksums.
# Fails if one isn't signed with Blitz's own key: phones refuse an update signed with another.
set -euo pipefail
version=${1#v}
certificate=6a8176acceeb3802f30a761b3b0f9ff75989bea1d4bb37faa00fb708a018c532
apksigner="$ANDROID_HOME/build-tools/37.0.0/apksigner"
.github/version.sh "$1"
mkdir -p "$2"
for abi in arm64-v8a armeabi-v7a; do
    apk="$2/BlitzFiles-$version-$abi.apk"
    cp "app/build/outputs/apk/release/app-$abi-release.apk" "$apk"
    signer=$("$apksigner" verify --print-certs "$apk")
    [[ $signer == *"SHA-256 digest: $certificate"* ]] || {
        echo "$apk isn't signed with Blitz's key." >&2
        exit 1
    }
done
cd "$2"
sha256sum -- *.apk | tee SHA256SUMS.txt
