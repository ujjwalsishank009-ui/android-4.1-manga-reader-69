# Webtoon Reader (Android 4.1+)

Offline vertical-scroll reader with a library. No dependencies, no network, no ads.

**Library** - pick one folder; each sub-folder is a series (covers, unread badges, sort A-Z / recent).
Same layout as Mihon/Tachiyomi "local source": `Library/Series/Chapter.cbz` or `Library/Series/Chapter/001.jpg`.
A `cover.jpg` inside a series folder is used as its cover. Loose .cbz/.zip files in the library show up as one-shot series.

**Reader** - continuous vertical scroll, tall strips handled, position remembered, chapters auto-marked read.
Tap the middle for the panel (position slider, Prev/Next chapter, brightness + Auto toggle).
Tap top/bottom quarter or use volume keys to page. Long-press a chapter in the list to toggle read/unread.

**Storage** - the folder picker lists internal storage and every SD card / USB volume it can find. Android 6-10 asks for the storage permission; Android 11+ asks for "All files access" (menu > Storage access).

Formats: .cbz, .zip, image folders (jpg/png/webp/gif/bmp). Not supported: RAR/CBR, 7z, PDF, EPUB.

## Build the APK (no installs needed)
1. New GitHub repo, upload ALL files from this folder (keep `.github` and `app`).
2. Actions tab -> "Build APK" runs automatically. When green, get the APK from:
   - the repo's **Releases** (right side of the repo page) -> WebtoonReader.apk, or
   - the run page -> Artifacts -> WebtoonReader-apk.
3. Copy to the phone, allow unknown sources, install.
