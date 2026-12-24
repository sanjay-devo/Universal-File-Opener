# Universal File Opener

Native Android (Kotlin) file viewer. Package `com.fileopener.icc`, v1.0.0.

Opens images (JPG, PNG, WEBP, GIF, BMP, SVG, HEIC, AVIF, ICO), PDF, DOC/DOCX/ODT/RTF/TXT, XLS/XLSX/ODS/CSV, PPT/PPTX/ODP, XML/JSON/HTML/text and code, plus ZIP, CBZ, EPUB and APK details, fully offline. Asks for All files access to browse and search the whole storage (SAF folders still supported for SD cards). No internet.

Build: add `keystore.properties` (storeFile, storePassword, keyAlias, keyPassword) in the project root, then `./gradlew assembleRelease bundleRelease`.

## Latest release: 1.0.1

Signed APK: [`release/1.0.1/UniversalFileOpener-1.0.1.apk`](release/1.0.1/UniversalFileOpener-1.0.1.apk) and AAB: [`release/1.0.1/UniversalFileOpener-1.0.1.aab`](release/1.0.1/UniversalFileOpener-1.0.1.aab) (versionCode 2, minSdk 24, targetSdk 37). SHA-256 in `release/1.0.1/SHA256SUMS`. Installs over 1.0.0 as an update.

What's new: All files access at startup, content-based file detection, ZIP / CBZ / EPUB / APK support, Share / File info / Full screen in the viewer, password-protected PDFs, reading position, Home · Browse · Recent navigation. Full list in [CHANGELOG.md](CHANGELOG.md).

Older: [`release/1.0.0`](release/1.0.0/UniversalFileOpener-1.0.0.apk).

Signing certificate SHA-256: `d2d3b2d36de659d6975b3552455e6d7a88a9274d7b0c1cb5559eb27417afaa82`. Use the same `fileopener-release.jks` for every future update, or Android will refuse to install it over the existing app.
