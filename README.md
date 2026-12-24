# Universal File Opener

Native Android (Kotlin) file viewer. Package `com.fileopener.icc`, v1.0.0.

Opens images (JPG, PNG, WEBP, GIF, BMP, SVG), PDF, DOC/DOCX/ODT/RTF/TXT, XLS/XLSX/ODS/CSV, PPT/PPTX/ODP, and XML/JSON/HTML/text, fully offline. Uses the Storage Access Framework, no storage permissions, no internet.

Build: add `keystore.properties` (storeFile, storePassword, keyAlias, keyPassword) in the project root, then `./gradlew assembleRelease bundleRelease`.

## Release 1.0.0

Signed APK: [`release/1.0.0/UniversalFileOpener-1.0.0.apk`](release/1.0.0/UniversalFileOpener-1.0.0.apk) (versionCode 1, minSdk 24, targetSdk 37, APK Signature Scheme v2). SHA-256 in `release/1.0.0/SHA256SUMS`.

Signing certificate SHA-256: `d2d3b2d36de659d6975b3552455e6d7a88a9274d7b0c1cb5559eb27417afaa82`. Use the same `fileopener-release.jks` for every future update, or Android will refuse to install it over this version.
