package com.fileopener.icc

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

enum class Category(@param:StringRes val label: Int, @param:DrawableRes val icon: Int, @param:ColorRes val bg: Int, @param:ColorRes val fg: Int) {
    IMAGE(R.string.cat_images, R.drawable.ic_image, R.color.t_image_bg, R.color.t_image),
    PDF(R.string.cat_pdf, R.drawable.ic_picture_as_pdf, R.color.t_pdf_bg, R.color.t_pdf),
    DOC(R.string.cat_docs, R.drawable.ic_description, R.color.t_doc_bg, R.color.t_doc),
    SHEET(R.string.cat_sheets, R.drawable.ic_table_chart, R.color.t_sheet_bg, R.color.t_sheet),
    SLIDE(R.string.cat_slides, R.drawable.ic_slideshow, R.color.t_slide_bg, R.color.t_slide),
    TEXT(R.string.cat_text, R.drawable.ic_code, R.color.t_text_bg, R.color.t_text)
}

enum class Kind(val category: Category) {
    BITMAP(Category.IMAGE), GIF(Category.IMAGE), SVG(Category.IMAGE),
    PDF(Category.PDF),
    DOCX(Category.DOC), DOC(Category.DOC), ODT(Category.DOC), RTF(Category.DOC), TXT(Category.DOC),
    XLSX(Category.SHEET), XLS(Category.SHEET), ODS(Category.SHEET), CSV(Category.SHEET),
    PPTX(Category.SLIDE), PPT(Category.SLIDE), ODP(Category.SLIDE),
    HTML(Category.TEXT), JSON(Category.TEXT), XML(Category.TEXT), CODE(Category.TEXT);

    companion object {
        private val byExt = mapOf(
            "jpg" to BITMAP, "jpeg" to BITMAP, "png" to BITMAP, "webp" to BITMAP, "bmp" to BITMAP, "heic" to BITMAP, "heif" to BITMAP,
            "gif" to GIF, "svg" to SVG,
            "pdf" to PDF,
            "docx" to DOCX, "docm" to DOCX, "dotx" to DOCX, "doc" to DOC, "dot" to DOC, "odt" to ODT, "rtf" to RTF, "txt" to TXT,
            "xlsx" to XLSX, "xlsm" to XLSX, "xls" to XLS, "ods" to ODS, "csv" to CSV, "tsv" to CSV,
            "pptx" to PPTX, "ppsx" to PPTX, "ppt" to PPT, "pps" to PPT, "odp" to ODP,
            "html" to HTML, "htm" to HTML, "xhtml" to HTML, "json" to JSON, "xml" to XML,
            "md" to CODE, "log" to CODE, "ini" to CODE, "cfg" to CODE, "conf" to CODE, "yaml" to CODE, "yml" to CODE,
            "properties" to CODE, "kt" to CODE, "java" to CODE, "js" to CODE, "ts" to CODE, "css" to CODE, "py" to CODE,
            "c" to CODE, "cpp" to CODE, "h" to CODE, "sh" to CODE, "sql" to CODE, "gradle" to CODE, "toml" to CODE, "srt" to CODE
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
            "application/vnd.ms-powerpoint" to PPT, "application/vnd.oasis.opendocument.presentation" to ODP,
            "text/html" to HTML, "application/json" to JSON, "text/xml" to XML, "application/xml" to XML,
            "image/gif" to GIF, "image/svg+xml" to SVG, "text/plain" to TXT
        )

        fun ext(name: String): String = name.substringAfterLast('.', "").lowercase()

        fun of(name: String?, mime: String?): Kind? {
            name?.let { byExt[ext(it)]?.let { k -> return k } }
            val m = mime?.lowercase() ?: return null
            byMime[m]?.let { return it }
            if (m.startsWith("image/")) return BITMAP
            if (m.startsWith("text/")) return CODE
            return null
        }
    }
}
