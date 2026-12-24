package com.fileopener.icc

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import java.io.InputStream
import java.util.zip.ZipInputStream

enum class Category(@param:StringRes val label: Int, @param:DrawableRes val icon: Int, @param:ColorRes val bg: Int, @param:ColorRes val fg: Int) {
    IMAGE(R.string.cat_images, R.drawable.ic_image, R.color.t_image_bg, R.color.t_image),
    PDF(R.string.cat_pdf, R.drawable.ic_picture_as_pdf, R.color.t_pdf_bg, R.color.t_pdf),
    DOC(R.string.cat_docs, R.drawable.ic_description, R.color.t_doc_bg, R.color.t_doc),
    SHEET(R.string.cat_sheets, R.drawable.ic_table_chart, R.color.t_sheet_bg, R.color.t_sheet),
    SLIDE(R.string.cat_slides, R.drawable.ic_slideshow, R.color.t_slide_bg, R.color.t_slide),
    TEXT(R.string.cat_text, R.drawable.ic_code, R.color.t_text_bg, R.color.t_text),
    ARCHIVE(R.string.cat_archives, R.drawable.ic_folder_open, R.color.t_folder_bg, R.color.t_folder),
    OTHER(R.string.cat_other, R.drawable.ic_draft, R.color.t_text_bg, R.color.t_text)
}

enum class Kind(val category: Category) {
    BITMAP(Category.IMAGE), GIF(Category.IMAGE), SVG(Category.IMAGE),
    PDF(Category.PDF),
    DOCX(Category.DOC), DOC(Category.DOC), ODT(Category.DOC), RTF(Category.DOC), TXT(Category.DOC),
    XLSX(Category.SHEET), XLS(Category.SHEET), ODS(Category.SHEET), CSV(Category.SHEET),
    PPTX(Category.SLIDE), PPT(Category.SLIDE), ODP(Category.SLIDE),
    HTML(Category.TEXT), JSON(Category.TEXT), XML(Category.TEXT), CODE(Category.TEXT),
    ZIP(Category.ARCHIVE), CBZ(Category.ARCHIVE), EPUB(Category.ARCHIVE), APK(Category.ARCHIVE);

    companion object {
        private val byExt = mapOf(
            "jpg" to BITMAP, "jpeg" to BITMAP, "jfif" to BITMAP, "png" to BITMAP, "webp" to BITMAP, "bmp" to BITMAP, "heic" to BITMAP, "heif" to BITMAP,
            "avif" to BITMAP, "ico" to BITMAP, "dng" to BITMAP,
            "gif" to GIF, "svg" to SVG,
            "pdf" to PDF,
            "docx" to DOCX, "docm" to DOCX, "dotx" to DOCX, "dotm" to DOCX, "doc" to DOC, "dot" to DOC, "odt" to ODT, "ott" to ODT, "rtf" to RTF, "txt" to TXT,
            "xlsx" to XLSX, "xlsm" to XLSX, "xltx" to XLSX, "xls" to XLS, "xlt" to XLS, "ods" to ODS, "ots" to ODS, "csv" to CSV, "tsv" to CSV,
            "pptx" to PPTX, "ppsx" to PPTX, "potx" to PPTX, "pptm" to PPTX, "ppt" to PPT, "pps" to PPT, "pot" to PPT, "odp" to ODP, "otp" to ODP,
            "html" to HTML, "htm" to HTML, "xhtml" to HTML, "json" to JSON, "xml" to XML,
            "md" to CODE, "markdown" to CODE, "log" to CODE, "ini" to CODE, "cfg" to CODE, "conf" to CODE, "yaml" to CODE, "yml" to CODE,
            "properties" to CODE, "kt" to CODE, "kts" to CODE, "java" to CODE, "js" to CODE, "jsx" to CODE, "ts" to CODE, "tsx" to CODE,
            "css" to CODE, "py" to CODE, "rs" to CODE, "go" to CODE, "swift" to CODE, "dart" to CODE, "php" to CODE, "rb" to CODE,
            "c" to CODE, "cpp" to CODE, "cc" to CODE, "h" to CODE, "hpp" to CODE, "cs" to CODE, "sh" to CODE, "bat" to CODE, "sql" to CODE,
            "gradle" to CODE, "toml" to CODE, "srt" to CODE, "vtt" to CODE, "env" to CODE, "gitignore" to CODE,
            "zip" to ZIP, "jar" to ZIP, "cbz" to CBZ, "epub" to EPUB, "apk" to APK
        )
        private val byMime = mapOf(
            "application/pdf" to PDF,
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to DOCX,
            "application/msword" to DOC, "application/vnd.oasis.opendocument.text" to ODT,
            "application/rtf" to RTF, "text/rtf" to RTF,
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to XLSX,
            "application/vnd.ms-excel" to XLS, "application/vnd.oasis.opendocument.spreadsheet" to ODS,
            "text/csv" to CSV, "text/comma-separated-values" to CSV, "text/tab-separated-values" to CSV,
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" to PPTX,
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow" to PPTX,
            "application/vnd.ms-powerpoint" to PPT, "application/vnd.oasis.opendocument.presentation" to ODP,
            "text/html" to HTML, "application/json" to JSON, "text/xml" to XML, "application/xml" to XML,
            "image/gif" to GIF, "image/svg+xml" to SVG, "text/plain" to TXT,
            "application/zip" to ZIP, "application/x-zip-compressed" to ZIP, "application/java-archive" to ZIP,
            "application/vnd.comicbook+zip" to CBZ, "application/x-cbz" to CBZ,
            "application/epub+zip" to EPUB, "application/vnd.android.package-archive" to APK
        )

        fun ext(name: String): String = name.substringAfterLast('.', "").lowercase()

        fun of(name: String?, mime: String?): Kind? {
            name?.let { byExt[ext(it)]?.let { k -> return k } }
            val m = mime?.lowercase()?.substringBefore(';')?.trim() ?: return null
            byMime[m]?.let { return it }
            if (m.startsWith("image/")) return BITMAP
            if (m.startsWith("text/")) return CODE
            return null
        }
    }
}

/**
 * Content-based format detection (magic bytes + container inspection).
 * Order of trust: signature/structure first, then extension, then MIME.
 */
object Detect {
    private fun startsWith(b: ByteArray, vararg sig: Int): Boolean =
        b.size >= sig.size && sig.indices.all { sig[it] < 0 || (b[it].toInt() and 0xFF) == sig[it] }

    private fun ascii(b: ByteArray, off: Int, s: String): Boolean =
        b.size >= off + s.length && s.indices.all { b[off + it].toInt().toChar() == s[it] }

    /** Signature-only guess from the first bytes; ZIP/OLE need [refine]. */
    fun sniff(b: ByteArray): Kind? = when {
        ascii(b, 0, "%PDF") -> Kind.PDF
        startsWith(b, 0x89, 0x50, 0x4E, 0x47) -> Kind.BITMAP
        startsWith(b, 0xFF, 0xD8, 0xFF) -> Kind.BITMAP
        ascii(b, 0, "GIF8") -> Kind.GIF
        ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP") -> Kind.BITMAP
        ascii(b, 0, "BM") && b.size > 14 -> Kind.BITMAP
        startsWith(b, 0x00, 0x00, 0x01, 0x00) -> Kind.BITMAP // ICO
        ascii(b, 4, "ftyp") && (ascii(b, 8, "heic") || ascii(b, 8, "heix") || ascii(b, 8, "mif1") || ascii(b, 8, "msf1") || ascii(b, 8, "avif") || ascii(b, 8, "avis")) -> Kind.BITMAP
        startsWith(b, 0x50, 0x4B, 0x03, 0x04) -> Kind.ZIP
        startsWith(b, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> Kind.DOC // OLE2: doc/xls/ppt
        ascii(b, 0, "{\\rtf") -> Kind.RTF
        else -> null
    }

    /** Looks at ZIP entry names to tell OOXML/ODF/EPUB/APK/CBZ apart without extracting anything. */
    fun zipKind(input: InputStream): Kind {
        var images = 0; var others = 0
        ZipInputStream(input.buffered()).use { z ->
            var n = 0
            while (n++ < 400) {
                val e = runCatching { z.nextEntry }.getOrNull() ?: break
                val name = e.name
                when {
                    name == "mimetype" -> {
                        val m = String(z.readNBytesCompat(80)).trim()
                        return when {
                            m == "application/epub+zip" -> Kind.EPUB
                            m.endsWith("opendocument.text") || m.endsWith("opendocument.text-template") -> Kind.ODT
                            m.endsWith("opendocument.spreadsheet") || m.endsWith("opendocument.spreadsheet-template") -> Kind.ODS
                            m.endsWith("opendocument.presentation") || m.endsWith("opendocument.presentation-template") -> Kind.ODP
                            else -> Kind.ZIP
                        }
                    }
                    name.startsWith("word/") -> return Kind.DOCX
                    name.startsWith("xl/") -> return Kind.XLSX
                    name.startsWith("ppt/") -> return Kind.PPTX
                    name == "AndroidManifest.xml" || name == "classes.dex" -> return Kind.APK
                    name.startsWith("META-INF/container.xml") -> return Kind.EPUB
                }
                if (!e.isDirectory) {
                    if (Kind.ext(name) in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")) images++ else if (!name.endsWith(".xml") && !name.endsWith(".txt")) others++
                }
            }
        }
        return if (images > 0 && others == 0) Kind.CBZ else Kind.ZIP
    }

    private fun InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = ByteArray(n); var off = 0
        while (off < n) { val r = read(out, off, n - off); if (r <= 0) break; off += r }
        return out.copyOf(off)
    }

    /**
     * Resolves the final kind. [head] is the first bytes, [openZip] re-opens the stream for container checks.
     * Returns the detected kind and whether the declared extension disagrees with the content.
     */
    fun resolve(name: String?, mime: String?, head: ByteArray, openZip: () -> InputStream): Pair<Kind?, Boolean> {
        val declared = Kind.of(name, mime)
        val sig = sniff(head)
        val detected: Kind? = when (sig) {
            null -> null
            Kind.ZIP -> {
                // Trust specific extensions that are zip-based when the structure agrees; otherwise inspect.
                val z = runCatching { openZip().use { zipKind(it) } }.getOrDefault(Kind.ZIP)
                if (z == Kind.ZIP && declared == Kind.CBZ) Kind.CBZ else z
            }
            Kind.DOC -> if (declared == Kind.DOC || declared == Kind.XLS || declared == Kind.PPT) declared else Kind.DOC
            Kind.BITMAP -> if (declared == Kind.BITMAP) declared else Kind.BITMAP
            else -> sig
        }
        if (detected == null) {
            // No signature: text-like or unknown. If declared kind needs a signature, it is wrong.
            val needsSig = declared in setOf(Kind.PDF, Kind.DOCX, Kind.XLSX, Kind.PPTX, Kind.ODT, Kind.ODS, Kind.ODP, Kind.ZIP, Kind.CBZ, Kind.EPUB, Kind.APK, Kind.GIF)
            if (declared != null && !needsSig) return declared to false
            if (looksLikeText(head)) return (if (declared == null || needsSig) Kind.TXT else declared) to (declared != null && needsSig)
            return declared to false
        }
        val mismatch = declared != null && declared != detected &&
            !(declared.category == Category.IMAGE && detected.category == Category.IMAGE)
        return detected to mismatch
    }

    fun looksLikeText(b: ByteArray): Boolean {
        if (b.isEmpty()) return true
        if (b.size >= 2 && ((b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) || (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()))) return true
        var bad = 0
        for (x in b) { val v = x.toInt() and 0xFF; if (v == 0 || (v < 9) || (v in 14..31 && v != 27)) bad++ }
        return bad * 100 / b.size < 2
    }
}
