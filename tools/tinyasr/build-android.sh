#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles native/tinyasr-jni to app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so
# Requires rustup target aarch64-linux-android and an Android NDK.

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "${ANDROID_HOME}/ndk" ]; then
  NDK="$(ls -1d "${ANDROID_HOME}/ndk"/* | sort -V | tail -n 1)"
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  echo "ERROR: Android NDK not found (set ANDROID_NDK_HOME or ANDROID_NDK_ROOT)" >&2
  exit 1
fi

HOST_TAG="linux-x86_64"
if [ "$(uname -s)" = "Darwin" ]; then
  HOST_TAG="darwin-x86_64"
fi

TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
LINKER="$TOOLCHAIN/aarch64-linux-android26-clang"
if [ ! -x "$LINKER" ]; then
  echo "ERROR: NDK linker not found at $LINKER" >&2
  exit 1
fi

rustup target add aarch64-linux-android >/dev/null 2>&1 || true

cd "$ROOT_DIR/native/tinyasr-jni"
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$LINKER" \
  cargo build --release --target aarch64-linux-android

OUT_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_DIR"
cp "target/aarch64-linux-android/release/libtinyasr_jni.so" "$OUT_DIR/libtinyasr_jni.so"
ls -lh "$OUT_DIR/libtinyasr_jni.so"
