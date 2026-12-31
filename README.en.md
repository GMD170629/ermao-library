# Ermao Books

English | [简体中文](README.md)

**A home library where everyone keeps their own place.**

Ermao Books runs on your NAS or home server. Scan the folders where you keep ebooks, comics, PDFs and audiobooks, then search by title, author or tag in a browser on your computer or phone.

You can be on chapter three while someone else is on chapter ten of the same book. Each account has its own shelves and reading progress. Choose which libraries to share with each person.

[Watch the video guide](https://www.bilibili.com/video/BV1DaU8zkEBv/) · [Visit the website](https://embook.xyz/)

## From sorting your collection to settling in with a book

- **Organize your library.** Add missing covers and edit authors, series and tags in bulk. Use smart shelves to group books automatically and check your collection for duplicates, missing files and gaps in a series.
- **Read ebooks.** Choose a font, page background and page-turn style. Search a chapter or the whole book, highlight a passage, take notes or turn a quote into an image.
- **Follow the panels.** Press and hold a comic page to zoom in panel by panel, or switch back to the full page. Turn the last page to continue into the next volume.
- **Work with PDFs.** Crop margins, scroll continuously, search for a phrase and annotate the original text. You can also recognize text on scanned pages.
- **Listen as you go.** Have an ebook read aloud from the current page, or play a multi-track audiobook at your preferred speed and set a sleep timer. Sign in with the same account to sync reading and listening progress across devices.
- **Use another reader.** Set up email delivery to send EPUBs and PDFs to Kindle. Enable OPDS to browse and download books in compatible readers. Third-party reading progress does not sync.

Common formats include EPUB, MOBI, AZW3, TXT, PDF, CBZ/CBR and ZIP/RAR comic archives, plus M4B, MP3, and FLAC audio. Import support does not guarantee playback on every device: audio is not transcoded and requires a compatible decoder. DRM-protected files are unsupported.

[Download the fnOS package, Android APK or iOS IPA](https://github.com/GMD170629/ermao-library/releases) · [fnOS guide](deploy/fnos/README.md). The iOS IPA is unsigned. Sign it before installing it on your device.

### Android updates and optional components

For a stable release with optional components, install the main file ending in `-android.apk` first. Sign in to an updated library server and open **Me → About** to check for updates. Install text recognition or on-device translation when prompted in a comic or scanned PDF, or manage them under **Me → Optional components**. Save your reading progress before confirming the Android installation prompt.

App and component downloads use the library server’s update proxy settings. App updates include any components already installed. Google ML Kit downloads translation language models directly from Google on your device.

## Install with Docker

Supports amd64 / arm64. Create `library` and `data/storage` folders in your deployment directory, then save this as `compose.yaml`:

```yaml
services:
  web:
    image: gamersgu/shuku-starship-web:prod
    restart: unless-stopped
    user: "${PUID:-1000}:${PGID:-1000}"
    environment:
      STORAGE_ROOT: /app/storage
      PORT: 3000
      HOSTNAME: 0.0.0.0
    ports:
      - "3000:3000"
    volumes:
      - ./data/storage:/app/storage
      - ./library:/libraries/books
```

Run `docker compose up -d` and open `http://your-server:3000`.

1. Follow setup to create an account, add `/libraries/books`, and choose its organization mode.
2. Place books in `library` using the [folder layout rules](docs/library-root-layout.md), then scan them into your library.
3. Choose a book to read or an audiobook to play.

For existing books, replace `./library` with their directory. The container uses UID/GID `1000:1000`; adjust `PUID`/`PGID` in `.env` if needed. This user needs read/write access to `data/storage` and read access to books, plus write access for uploads. Keep the data mount. See the [deployment guide](docs/library-root-layout.md#部署挂载) for more options.

## Guides and community

[Official site](https://embook.xyz/) · [Wiki](https://github.com/GMD170629/ermao-library/wiki) · [Docs](docs/README.md) · [Report an issue](https://github.com/GMD170629/ermao-library/issues) · QQ group: `154560969` · [MIT license](LICENSE)
