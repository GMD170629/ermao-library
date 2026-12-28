#!/bin/sh
set -eu

script_directory=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
archive_root=$(CDPATH= cd -- "$script_directory/.." && pwd)
output_directory="$archive_root/Frameworks/ErmaoArchiveCore.xcframework"
if [ -e "$output_directory" ]; then
    echo "Refusing to overwrite existing artifact: $output_directory" >&2
    exit 1
fi

work_directory=$(mktemp -d)
trap 'rm -rf "$work_directory"' EXIT HUP INT TERM
combined_library="$work_directory/combined.a"
framework_directory="$work_directory/ErmaoArchiveCore.framework"

TARGET_TEMP_DIR="$work_directory" BUILT_PRODUCTS_DIR="$work_directory" \
    SDKROOT=iphoneos ARCHS=arm64 IPHONEOS_DEPLOYMENT_TARGET=16.0 \
    sh "$script_directory/build_ios_library.sh"

mkdir -p "$framework_directory/Headers" "$framework_directory/Modules" "$(dirname -- "$output_directory")"
libtool -static \
    "$work_directory/libErmaoArchiveCore.a" \
    "$work_directory/libErmaoComicCodecs.a" \
    -o "$combined_library"
cp "$combined_library" "$framework_directory/ErmaoArchiveCore"
cp "$archive_root/include/archive_core.h" "$framework_directory/Headers/ErmaoArchiveCore.h"
cp "$archive_root/include/framework.modulemap" "$framework_directory/Modules/module.modulemap"
cp "$archive_root/include/Info.plist" "$framework_directory/Info.plist"
xcodebuild -create-xcframework \
    -framework "$framework_directory" \
    -output "$output_directory"

echo "Created $output_directory (iphoneos arm64 only)"
