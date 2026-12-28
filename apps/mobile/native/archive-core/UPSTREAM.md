# Archive Core upstream lock

- Upstream: `libarchive/libarchive`
- Version: `3.8.9`
- Release asset: `libarchive-3.8.9.tar.xz`
- SHA-256: `888c934f9d95648ecb9163dc8e23ab80a476ecb81a8f1154704a227b5b676dde`
- License: BSD 2-Clause; the unmodified upstream license is vendored at
  `vendor/libarchive-3.8.9/COPYING`.

The libarchive wrapper registers the no-filter reader for ZIP, RAR and RAR5.

## 7-Zip

- Upstream [7-Zip 26.06 source](https://github.com/ip7z/7zip/releases/download/26.06/7z2606-src.tar.xz)
- Vendored release `vendor/7z2606-src.tar.xz`
- SHA-256 `a4e374c8f864f51df48c2cfd0e1413ec3b2ea030deae852d6a655402ebb61ac4`
- The original license notices and LGPL license text are in `DOC/License.txt`
  and `DOC/copying.txt` inside the release.

`seven_zip.cmake` extracts the source into the build tree and selects the 7z,
ZIP, RAR and RAR5 readers for 7z archives, nested archives and password entry.
It scopes key caches to each call and compiles the common ZIP method properties
in extraction mode. `src/zip_read_only.cpp` supplies the remaining input
handler methods. All clients use the same in-memory, read-only archive ABI.
No filesystem extraction or writing APIs are exposed.

## Building for iPhone

SwiftPM imports the C declarations in `include/module.modulemap`. The Xcode
build phase runs `scripts/build_ios_library.sh` against the same CMake targets
as Android. It needs CMake 3.22 or newer. It checks the shell and Homebrew
paths and then the Android SDK installation of CMake 3.22.1. Set
`ERMAO_CMAKE_BINARY` to the executable if it is installed elsewhere.

The app links the core and force-loads the static codec registrations. The
optional `scripts/build_ios_xcframework.sh` packages a standalone arm64
device artifact for other consumers. Those consumers must force-load the
combined static framework to include the registrations. The app always
builds from source and does not read the packaged artifact.
