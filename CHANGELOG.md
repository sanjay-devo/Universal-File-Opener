# Changelog

## 1.0.1 (versionCode 2) – 2026-12-24

**Storage**
- Asks for **All files access** at startup (Android 11+: system toggle; Android 7–10: storage permission). Once allowed, Internal storage is browsed, indexed and searched directly; adding SAF folders is still available for SD cards / USB.
- File sharing and "Open with" go through a FileProvider, so files from internal storage open safely in other apps.

**File detection**
- New central detector: file signature (magic bytes) and container structure first, then extension, then MIME.
- Detects wrong extensions (a notice says what the file really is) and files without extensions; text files are recognised by content.
- ZIP containers are inspected without extracting: DOCX/XLSX/PPTX, ODT/ODS/ODP, EPUB, APK, CBZ.

**New formats**
- ZIP / JAR: read-only listing of entries and sizes (nothing extracted).
- CBZ comics: page-by-page images.
- EPUB: chapters in spine order with inline images.
- APK: app name, package, version, min/target SDK, install status and permissions (not installed or run).
- Images: AVIF, ICO, DNG, JFIF. Documents: OTT, DOTM, XLTX, OTS, POTX, PPTM, OTP. Code: Rust, Go, Swift, Dart, PHP, Ruby, C#, TSX/JSX, KTS and more.
- "Other" category for every remaining file, with Open with another app.

**Viewer**
- New ⋮ menu: Share, File info, Full screen, Open with another app.
- Full screen mode (back exits).
- Remembers the last page of PDFs, EPUBs and paged documents.
- Password-protected PDFs: password prompt on Android 15+, clear message on older versions (instead of "not accessible").
- Clearer errors: missing file, empty document, password-protected.
- Text/code: basic syntax highlighting, optional line numbers, word-wrap toggle.
- ACTION_SEND_MULTIPLE support and more MIME types (ZIP, EPUB, APK, octet-stream) so the app shows up for files from WhatsApp, Gmail, browsers.

**Navigation & screens**
- Bottom navigation is now Home · Browse · Recent; Settings moved to the top bar.
- 8 categories on Home: Images, PDF, Docs, Sheets, Slides, Text, Archives, Other.
- Sorting: Name A–Z / Z–A, Recently / Oldest modified, Largest / Smallest, File type.
- Recent and file lists: ⋮ menu with Open, Share, File info, Remove from recent (never deletes the file).
- File info: name, format, type, MIME, exact size, modified date, location, Copy name, Share.
- Settings: storage access status, viewer options, clear recent history, cache size + clear cache, About (version, package, privacy).

**Fixes**
- Kotlin annotation-target warnings (1.0.0 build).

## 1.0.0 (versionCode 1)
- First release.
