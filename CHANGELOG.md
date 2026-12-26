# Changelog

## 1.0.7 (versionCode 7) – 2026-12-26
- PowerPoint: new renderer that keeps the original layout. Every text box, shape, picture, table and line sits at its real position and size; slide, layout and master backgrounds (solid, gradient, picture), theme colours (lumMod/lumOff/tint/shade), fonts, font sizes, bold/italic/underline, alignment, bullets and numbering, rotation, picture crop and rounded/elliptical shapes are applied. Text scales with the slide, so it looks the same on any screen.
- Slides scroll up and down in one list like Google Slides (no more left/right paging); the page counter follows the scroll and prev/next jump to a slide. ODP slides use the same vertical list.
- Present (Play): one slide fills the screen at its real aspect ratio on a black background; tap right/left for next/previous.
- APK: opening an .apk starts the install straight away (system install screen via PackageInstaller); first time it opens Install unknown apps for this app and continues by itself after you allow it. Install icon in the top bar to try again; package details stay behind.
- PDF: long-press no longer says "No text here" on pages that have text. Android's PdfRenderer returns the page text as one block with no bounds, so line boxes are now rebuilt with searchText() (word-by-word fallback).
- PDF: page thumbnails open inline as a grid like the slide grid (no popup); tap a page, back, or the grid icon to close.
- Settings › Default app › Set as default: an All switch plus one switch per file type (PDF, Word, Excel/CSV, PowerPoint, Text/code, Images, Archives, Other). Off hides the app from "Open with" for that type. Set default opens Android's picker (choose the app, then Always) or, if another app is default, that app's settings to clear it first; "Make default for all" walks every type in turn.
- Open-with handlers moved to one activity-alias per type, so a default chosen on an older version may need to be set once again.

## 1.0.6 (versionCode 6) – 2026-12-24
- Recent (and Recent on Home) now checks every saved file: a file that was deleted or moved shows "Deleted or moved" in red (dimmed row) instead of a blank row, and one whose permission was lost shows "No permission".
- Tapping a deleted file no longer opens the viewer to a generic error: a dialog says the file was deleted or moved, shows its last location, and offers Remove from recent.
- File info shows a Status line (Available / Deleted or moved / No permission); Open and Share are hidden for missing files.
- Viewer: a deleted file shows "File deleted" with an exact message and a Remove from recent button (Open with another app is hidden, since no app can open it). Opening a missing file no longer wipes its saved size and date in Recent.
- Size and date of recent files refresh from the file itself.

## 1.0.4 (versionCode 4) – 2026-12-24
- Browse opens like a phone file manager: every file, newest first, grouped by day (Today | N items), sections collapse on tap; each row shows size and folder. Folder icon in the top bar opens folder browsing (Internal storage and added folders).
- Bottom bar runs edge to edge under the gesture/navigation bar (no cut-off band).
- Settings: Theme is a dropdown (System default / Light / Dark).
- Touch feedback on icons and the bottom bar is a small circle just bigger than the icon.
- Headers on every screen use the app background colour; search bars are white.

## 1.0.3 (versionCode 3) – 2026-12-24

Google Docs / Sheets / Slides / Drive-style **view mode** toolbars (read-only, lightweight, no new libraries).

**Documents** (DOC, DOCX, ODT, RTF, TXT, EPUB)
- Top bar: Document outline (jump to any heading) and Find.
- ⋮ menu: Print layout (A4 page view), View page in light theme (dark mode), Word count, Text size, Go to page.

**Spreadsheets** (XLS, XLSX, ODS, CSV)
- Tap a cell: formula-style cell bar shows the cell reference (e.g. B7) and full value, selectable to copy.
- Go to cell (A1 style), Gridlines on/off, Zoom in/out, Find. Sheet tabs and frozen headers as before.

**Presentations** (PPT, PPTX, ODP)
- Grid view of all slides, tap to jump.
- Present mode: full screen + landscape, tap right to go forward, left to go back, back key exits.
- Speaker notes (PPTX), Find, Go to slide, light-theme slides in dark mode.

**PDF**
- Page thumbnails grid, Go to page, Page text, Print.

**Text & code**
- Word wrap and Line numbers toggles in the viewer, Word count, Text size.

**Everywhere**
- Print (Android print / Save as PDF), Share, File info, Full screen, Open with.
- Links inside documents no longer navigate away (offline, read-only).

## 1.0.2
- Home: category tiles no longer stretch when Recent is empty.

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
