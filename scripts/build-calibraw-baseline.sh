#!/usr/bin/env bash
set -euo pipefail

checkout=${1:?Usage: bash scripts/build-calibraw-baseline.sh /path/to/CalibRaw}
expected=1ceae7f06bb84ad818fc36c9b2c423a9b42ce9f2
cd "$checkout"
actual=$(git rev-parse HEAD)
if [[ "$actual" != "$expected" ]]; then
    printf 'Expected CalibRaw %s, found %s\n' "$expected" "$actual" >&2
    exit 1
fi

: "${ANDROID_HOME:?Point ANDROID_HOME to the Linux Android SDK}"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export RUSTUP_TOOLCHAIN=1.95.0
rustup target add aarch64-linux-android
if [[ $(cargo ndk --version 2>/dev/null || true) != 'cargo-ndk 4.1.2' ]]; then
    cargo install cargo-ndk --version 4.1.2 --locked
fi

mkdir -p android/native/downloads
python3 scripts/bootstrap_download.py \
    https://mirrors.edge.kernel.org/gnu/libiconv/libiconv-1.17.tar.gz \
    android/native/downloads/libiconv-1.17.tar.gz \
    8f74213b56238c85a50a5329f77e06198771e70dd9a739779f4c02f65d971313
bash scripts/generate_licenses.sh
bash gradlew --no-daemon --console=plain -p android assembleDebug -PcalibrawAbis=arm64-v8a
apk=android/app/build/outputs/apk/debug/app-debug.apk
test -s "$apk"
cargo xtask verify-android-16kb "$apk"
