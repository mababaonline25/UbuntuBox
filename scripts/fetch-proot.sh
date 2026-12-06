#!/usr/bin/env bash
# Downloads prebuilt static proot (+ loader) for Android and places them as
# app/src/main/jniLibs/<abi>/libproot.so and libproot-loader.so
# (Android only lets apps exec files that live in the native library dir.)
#
# Source: https://github.com/green-green-avk/build-proot-android  (GPLv2 proot, built for Android)
# If this URL ever changes, put your own binaries at the paths above and skip this script.
set -euo pipefail
cd "$(dirname "$0")/.."

BASE="${PROOT_BASE_URL:-https://github.com/green-green-avk/build-proot-android/raw/master/packages}"
declare -A MAP=( [aarch64]=arm64-v8a [arm]=armeabi-v7a [x86_64]=x86_64 )
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT

for arch in aarch64 arm x86_64; do
  abi="${MAP[$arch]}"; out="app/src/main/jniLibs/$abi"
  if [[ -f "$out/libproot.so" ]]; then echo "[$abi] already present"; continue; fi
  echo "[$abi] downloading..."
  if ! curl -fsSL "$BASE/proot-android-$arch.tar.gz" -o "$tmp/$arch.tgz"; then
    [[ "$arch" == aarch64 ]] && { echo "ERROR: cannot download arm64 proot"; exit 1; }
    echo "[$abi] skipped"; continue
  fi
  mkdir -p "$tmp/$arch" "$out"; tar -xzf "$tmp/$arch.tgz" -C "$tmp/$arch"
  p="$(find "$tmp/$arch" -type f -name proot | head -n1)"
  l="$(find "$tmp/$arch" -type f \( -name loader -o -name proot-loader \) | head -n1)"
  [[ -n "$p" ]] || { echo "ERROR: proot binary not found in archive"; exit 1; }
  cp "$p" "$out/libproot.so"
  [[ -n "$l" ]] && cp "$l" "$out/libproot-loader.so"
  chmod 755 "$out"/*.so
  echo "[$abi] ok"
done
