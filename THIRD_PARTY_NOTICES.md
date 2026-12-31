# Third-party notices

## Readium Web

The Web reader uses `@readium/navigator` 2.19.1 and `@readium/shared` 2.11.0.
Both packages are distributed under the BSD 3-Clause License. Their complete
license texts are included with the installed packages.

## libmobi

MOBI-family publication normalization uses the pinned libmobi 0.12 source in
`apps/mobile/native/mobi-core`. libmobi is distributed under LGPL-3.0-or-later;
the authoritative license and upstream provenance are retained in that
directory as `LICENSE` and `UPSTREAM.md` and are copied into the backend image.

## PDF.js

The PDF capability fallback uses `pdfjs-dist` 6.1.200 under the Apache License
2.0. Its complete license text is included with the installed package.

## Comic archives and page images

The mobile archive reader uses libarchive 3.8.9 (BSD 2-Clause) and selected
readers from [7-Zip 26.06](https://www.7-zip.org/), copyright © 1999–2026 Igor
Pavlov. 7-Zip is distributed under LGPL-2.1-or-later, with the unRAR license
restriction for the RAR decoder and BSD or public domain terms for individual
files. See `apps/mobile/native/archive-core/UPSTREAM.md` for the complete
source, notices, build changes and license locations. The unRAR code cannot
be used to recreate the RAR compression algorithm.

The Android HEIF and AVIF decoder uses [avif-coder 3.0.2](https://github.com/awxkee/avif-coder).
The server uses Pillow, pillow-heif, py7zr, pyzipper and rarfile. Their
respective license files are included in the installed distributions.

## Comic text recognition and translation

Web recognition runs [Tesseract.js and tesseract.js-core 7.0.0](https://github.com/naptha/tesseract.js)
under Apache-2.0. The [trained data](https://github.com/tesseract-ocr/tessdata_best)
are distributed under Apache-2.0 through the MIT-licensed
[`@tesseract.js-data` packages](https://github.com/naptha/tessdata).
English, simplified and traditional Chinese, Korean and Japanese (including
vertical Japanese) models are hosted with the app.

Android uses [ML Kit](https://developers.google.com/ml-kit) for on-device
recognition and [Google Translate](https://cloud.google.com/translate)
for on-device translation. Google and Google Translate are trademarks of Google LLC.
The light and dark artwork comes unmodified from the
[official attribution kit](https://docs.cloud.google.com/translate/attribution).
iOS uses Apple's Vision and Translation frameworks. The Web reader uses the
browser's Translator API where available.
