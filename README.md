# Universal File Opener

Native Android (Kotlin) file viewer. Package `com.fileopener.icc`, v1.0.0.

Opens images (JPG, PNG, WEBP, GIF, BMP, SVG, HEIC, AVIF, ICO), PDF, DOC/DOCX/ODT/RTF/TXT, XLS/XLSX/ODS/CSV, PPT/PPTX/ODP, XML/JSON/HTML/text and code, plus ZIP, CBZ, EPUB and APK details, fully offline. Asks for All files access to browse and search the whole storage (SAF folders still supported for SD cards). No internet.

Build: add `keystore.properties` (storeFile, storePassword, keyAlias, keyPassword) in the project root, then `./gradlew assembleRelease`.

## Latest release: 1.0.7

Signed APK: [`release/1.0.7/UniversalFileOpener-1.0.7.apk`](release/1.0.7/UniversalFileOpener-1.0.7.apk) (versionCode 7, minSdk 24, targetSdk 37). SHA-256 in `release/1.0.7/SHA256SUMS`. Installs over earlier versions as an update.

What's new in 1.0.7: PowerPoint slides look like the original (real positions, colours, backgrounds, fonts, bullets, tables, pictures); slides scroll up and down like Google Slides; Present fits the slide to the screen. Also: APK files install directly, Set as default page, PDF long-press text fix and inline page grid.

What's new in 1.0.4: Browse shows all files newest first grouped by day, edge-to-edge bottom bar, theme dropdown, smaller touch circles, header and search bar colours. In 1.0.3: Google Docs / Sheets / Slides style view mode (outline, word count, print layout, cell bar, go to cell, gridlines, slide grid, Present, speaker notes, PDF thumbnails, print). In 1.0.1: All files access at startup, content-based file detection, ZIP / CBZ / EPUB / APK support, Share / File info / Full screen in the viewer, password-protected PDFs, reading position, Home · Browse · Recent navigation. Full list in [CHANGELOG.md](CHANGELOG.md).

Older: [`release/1.0.5`](release/1.0.5/UniversalFileOpener-1.0.5.apk), [`release/1.0.4`](release/1.0.4/UniversalFileOpener-1.0.4.apk), [`release/1.0.3`](release/1.0.3/UniversalFileOpener-1.0.3.apk), [`release/1.0.1`](release/1.0.1/UniversalFileOpener-1.0.1.apk), [`release/1.0.0`](release/1.0.0/UniversalFileOpener-1.0.0.apk).

Signing certificate SHA-256: `d2d3b2d36de659d6975b3552455e6d7a88a9274d7b0c1cb5559eb27417afaa82`. Use the same `fileopener-release.jks` for every future update, or Android will refuse to install it over the existing app.
