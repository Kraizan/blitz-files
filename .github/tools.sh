#!/usr/bin/env bash
# Installs what the build needs beyond the runner's own tools: NDK $1 and Rust's Android targets.
set -euo pipefail
rustup toolchain install stable --profile minimal --no-self-update
rustup default stable
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
# "yes" is cut off once the licences are accepted, which is no failure.
(yes || true) | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install "ndk;$1" "build-tools;37.0.0" "platforms;android-36" > /dev/null
echo "sdk.dir=$ANDROID_HOME" > local.properties
