#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JNI_DIR="$ROOT_DIR/android/app/src/main/jniLibs"

for ABI in arm64-v8a armeabi-v7a; do
    OUT_DIR="$JNI_DIR/$ABI"
    mkdir -p "$OUT_DIR"
    URL="https://buildbot.libretro.com/nightly/android/latest/${ABI}/fbneo_libretro_android.so.zip"
    echo "Downloading FBNeo libretro core for ${ABI}..."
    curl -fsSL "$URL" -o "/tmp/fbneo_${ABI}.zip"
    unzip -oq "/tmp/fbneo_${ABI}.zip" -d "/tmp/fbneo_${ABI}"
    mv "/tmp/fbneo_${ABI}/fbneo_libretro_android.so" "$OUT_DIR/libfbneo_libretro_android.so"
    rm -rf "/tmp/fbneo_${ABI}.zip" "/tmp/fbneo_${ABI}"
    echo "Installed -> $OUT_DIR/libfbneo_libretro_android.so"
done
