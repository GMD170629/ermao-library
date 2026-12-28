#!/bin/sh
set -eu
archive_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
build_directory="${TARGET_TEMP_DIR}/ermao-archive"
# Xcode does not normally inherit the interactive shell's Homebrew path.
cmake_binary="${ERMAO_CMAKE_BINARY:-$(PATH="$PATH:/opt/homebrew/bin:/usr/local/bin" command -v cmake || true)}"
if [ -z "$cmake_binary" ]; then
    cmake_binary="${ANDROID_HOME:-$HOME/Library/Android/sdk}/cmake/3.22.1/bin/cmake"
fi
if [ ! -x "$cmake_binary" ]; then
    echo "error: Install CMake 3.22 or later, or set ERMAO_CMAKE_BINARY to the cmake executable." >&2
    exit 1
fi
"$cmake_binary" -S "$archive_root" -B "$build_directory" \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_SYSTEM_NAME=iOS \
    -DCMAKE_OSX_SYSROOT="$SDKROOT" \
    -DCMAKE_OSX_ARCHITECTURES="$ARCHS" \
    -DCMAKE_OSX_DEPLOYMENT_TARGET="$IPHONEOS_DEPLOYMENT_TARGET" \
    -DERMAO_ARCHIVE_BUILD_TESTS=OFF
"$cmake_binary" --build "$build_directory" --target ermao_archive_core --parallel
# The codec registrars must be force-loaded, independently of libarchive.
libtool -static "$build_directory/libermao_archive_core.a" \
    "$build_directory/libarchive/libarchive/libarchive.a" \
    -o "$BUILT_PRODUCTS_DIR/libErmaoArchiveCore.a"
cp "$build_directory/libermao_archive_codecs.a" "$BUILT_PRODUCTS_DIR/libErmaoComicCodecs.a"
