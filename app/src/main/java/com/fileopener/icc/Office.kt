package com.fileopener.icc

import android.util.Base64
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Result of converting a file: one or more HTML pages, shown single, as tabs (sheets) or paged (slides). */
class Rendered(val pages: List<String>, val labels: List<String> = emptyList(), val mode: Mode = Mode.SINGLE, val notice: Int? = null,
               val notes: List<String> = emptyList(), val deck: String? = null) {
    enum class Mode { SINGLE, TABS, PAGED }
}

class UnsupportedFile : Exception()

object Office {
    private const val MAX_ROWS = 3000
    private const val MAX_COLS = 200
    const val MAX_TEXT = 3 * 1024 * 1024

    // ---------- zip ----------
    fun readZip(input: InputStream): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(input.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                val name = e.name.trimStart('/')
                val isMedia = name.contains("media/") || name.startsWith("Pictures/")
                val limit = if (isMedia) 6L * 1024 * 1024 else 60L * 1024 * 1024
                if (isMedia && total > 40L * 1024 * 1024) continue
                val bytes = readLimited(z, limit) ?: continue
                total += bytes.size
                out[name] = bytes
            }
        }
        if (out.isEmpty()) throw IllegalStateException("empty")
        return out
    }

    private fun readLimited(s: InputStream, limit: Long): ByteArray? {
        val buf = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(16384)
        var n = 0L
        while (true) {
            val r = s.read(tmp)
            if (r < 0) break
            n += r
            if (n > limit) return null
            buf.write(tmp, 0, r)
        }
        return buf.toByteArray()
    }

    private fun parser(bytes: ByteArray): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(ByteArrayInputStream(bytes), null)
    }

    private fun XmlPullParser.attr(name: String): String? = getAttributeValue(null, name)

    private fun rels(zip: Map<String, ByteArray>, path: String): Map<String, String> {
        val bytes = zip[path] ?: return emptyMap()
        val base = path.substringBefore("_rels/")
        val m = HashMap<String, String>()
        val p = parser(bytes)
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "Relationship") {
                val id = p.attr("Id") ?: continue
                val t = p.attr("Target") ?: continue
                if (p.attr("TargetMode") == "External") continue
                m[id] = resolve(base, t)
            }
        }
        return m
    }

    private fun resolve(base: String, target: String): String {
        if (target.startsWith("/")) return target.trimStart('/')
        val parts = ArrayList(base.split('/').filter { it.isNotEmpty() })
        for (seg in target.split('/')) when (seg) {
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            ".", "" -> {}
            else -> parts += seg
        }
        return parts.joinToString("/")
    }

    private fun imgTag(zip: Map<String, ByteArray>, path: String?): String {
        val b = path?.let { zip[it] } ?: return ""
        val ext = Kind.ext(path)
        val mime = when (ext) { "png" -> "image/png"; "gif" -> "image/gif"; "bmp" -> "image/bmp"; "webp" -> "image/webp"; "svg" -> "image/svg+xml"; "jpg", "jpeg" -> "image/jpeg"; else -> return "" }
        return "<img src=\"data:$mime;base64,${Base64.encodeToString(b, Base64.NO_WRAP)}\">"
    }

    // ---------- DOCX ----------
    fun docx(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        val doc = zip["word/document.xml"] ?: throw UnsupportedFile()
        val rel = rels(zip, "word/_rels/document.xml.rels")
        val out = StringBuilder()
        val para = StringBuilder()
        var inPara = false; var inPPr = false; var inRPr = false; var inRun = false
        var pStyle = ""; var align = ""; var list = false
        var b = false; var i = false; var u = false; var st = false; var sz = 0; var color = ""; var hl = ""
        val p = parser(doc)
        fun flush() {
            val tag = when {
                pStyle.startsWith("Title", true) || pStyle.equals("Heading1", true) || pStyle == "1" -> "h1"
                pStyle.equals("Heading2", true) || pStyle.equals("Subtitle", true) || pStyle == "2" -> "h2"
                pStyle.startsWith("Heading", true) -> "h3"
                else -> "p"
            }
            val style = when (align) { "center" -> " style=\"text-align:center\""; "right", "end" -> " style=\"text-align:right\""; "both" -> " style=\"text-align:justify\""; else -> "" }
            val content = para.toString()
            out.append('<').append(tag).append(style).append('>')
            if (list) out.append("•&nbsp;&nbsp;")
            out.append(if (content.isEmpty()) "&nbsp;" else content).append("</").append(tag).append('>')
            para.setLength(0)
        }
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "w:p" -> { inPara = true; pStyle = ""; align = ""; list = false; para.setLength(0) }
                    "w:pPr" -> inPPr = true
                    "w:pStyle" -> if (inPPr) pStyle = p.attr("w:val") ?: ""
                    "w:jc" -> if (inPPr && !inRPr) align = p.attr("w:val") ?: ""
                    "w:numPr" -> if (inPPr) list = true
                    "w:r" -> { inRun = true; b = false; i = false; u = false; st = false; sz = 0; color = ""; hl = "" }
                    "w:rPr" -> inRPr = true
                    "w:b" -> if (inRun && inRPr) b = p.attr("w:val").let { it == null || it == "1" || it == "true" }
                    "w:i" -> if (inRun && inRPr) i = p.attr("w:val").let { it == null || it == "1" || it == "true" }
                    "w:u" -> if (inRun && inRPr) u = p.attr("w:val").let { it != null && it != "none" }
                    "w:strike" -> if (inRun && inRPr) st = p.attr("w:val").let { it == null || it == "1" || it == "true" }
                    "w:sz" -> if (inRun && inRPr) sz = p.attr("w:val")?.toIntOrNull() ?: 0
                    "w:color" -> if (inRun && inRPr) color = p.attr("w:val")?.takeIf { it.length == 6 && it != "000000" && it != "auto" } ?: ""
                    "w:highlight" -> if (inRun && inRPr) hl = p.attr("w:val") ?: ""
                    "w:t" -> {
                        val text = p.nextText()
                        if (text.isNotEmpty()) {
                            val css = StringBuilder()
                            if (b) css.append("font-weight:bold;"); if (i) css.append("font-style:italic;")
                            if (u || st) css.append("text-decoration:").append(if (u) "underline " else "").append(if (st) "line-through" else "").append(';')
                            if (sz in 8..144 && sz != 22 && sz != 24) css.append("font-size:").append(sz / 2).append("pt;")
                            if (color.isNotEmpty()) css.append("color:#").append(color).append(';')
                            if (hl.isNotEmpty() && hl != "none") css.append("background:").append(hl).append(";color:#1f1f1f;")
                            val t = Html.esc(text)
                            val target = if (inPara) para else out
                            if (css.isEmpty()) target.append(t) else target.append("<span style=\"").append(css).append("\">").append(t).append("</span>")
                        }
                    }
                    "w:tab" -> if (inRun) para.append("&emsp;")
                    "w:br", "w:cr" -> if (inRun) para.append("<br>")
                    "a:blip" -> (p.attr("r:embed") ?: p.attr("r:link"))?.let { (if (inPara) para else out).append(imgTag(zip, rel[it])) }
                    "v:imagedata" -> p.attr("r:id")?.let { (if (inPara) para else out).append(imgTag(zip, rel[it])) }
                    "w:tbl" -> out.append("<table>")
                    "w:tr" -> out.append("<tr>")
                    "w:tc" -> out.append("<td>")
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "w:p" -> { flush(); inPara = false }
                    "w:pPr" -> inPPr = false
                    "w:rPr" -> inRPr = false
                    "w:r" -> inRun = false
                    "w:tbl" -> out.append("</table>")
                    "w:tr" -> out.append("</tr>")
                    "w:tc" -> out.append("</td>")
                }
            }
        }
        return Rendered(listOf(Html.page(pal, "<div class=\"paper\">$out</div>")))
    }

    // ---------- ODF shared ----------
    private class OStyle(var bold: Boolean = false, var italic: Boolean = false, var underline: Boolean = false, var size: String = "", var color: String = "", var align: String = "") {
        fun css(): String = buildString {
            if (bold) append("font-weight:bold;"); if (italic) append("font-style:italic;"); if (underline) append("text-decoration:underline;")
            if (size.endsWith("pt")) append("font-size:").append(size).append(';')
            if (color.isNotEmpty() && color != "#000000") append("color:").append(color).append(';')
            if (align == "center" || align == "end" || align == "right" || align == "justify") append("text-align:").append(if (align == "end") "right" else align).append(';')
        }
    }

    private fun odfStyles(p: XmlPullParser, styles: HashMap<String, OStyle>, current: Array<OStyle?>) {
        when (p.name) {
            "style:style" -> { val s = OStyle(); p.attr("style:name")?.let { styles[it] = s }; current[0] = s }
            "style:text-properties" -> current[0]?.let { s ->
                if (p.attr("fo:font-weight") == "bold") s.bold = true
                if (p.attr("fo:font-style") == "italic") s.italic = true
                p.attr("style:text-underline-style")?.let { if (it != "none") s.underline = true }
                p.attr("fo:font-size")?.let { s.size = it }
                p.attr("fo:color")?.let { s.color = it }
            }
            "style:paragraph-properties" -> current[0]?.let { s -> p.attr("fo:text-align")?.let { s.align = it } }
        }
    }

    // ---------- ODT ----------
    fun odt(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        val content = zip["content.xml"] ?: throw UnsupportedFile()
        val styles = HashMap<String, OStyle>()
        val cur = arrayOfNulls<OStyle>(1)
        zip["styles.xml"]?.let { sx ->
            val p = parser(sx)
            while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG) odfStyles(p, styles, cur)
        }
        val out = StringBuilder()
        val p = parser(content)
        val stack = ArrayList<String>()
        var depthList = 0
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    odfStyles(p, styles, cur)
                    when (p.name) {
                        "text:h" -> {
                            val lvl = (p.attr("text:outline-level")?.toIntOrNull() ?: 1).coerceIn(1, 3)
                            out.append("<h$lvl>"); stack += "</h$lvl>"
                        }
                        "text:p" -> {
                            val css = p.attr("text:style-name")?.let { styles[it]?.css() } ?: ""
                            out.append(if (css.isEmpty()) "<p>" else "<p style=\"$css\">")
                            if (depthList > 0) out.append("•&nbsp;&nbsp;")
                            stack += "</p>"
                        }
                        "text:span" -> {
                            val css = p.attr("text:style-name")?.let { styles[it]?.css() } ?: ""
                            out.append(if (css.isEmpty()) "<span>" else "<span style=\"$css\">"); stack += "</span>"
                        }
                        "text:list-item" -> depthList++
                        "text:s" -> repeat((p.attr("text:c")?.toIntOrNull() ?: 1).coerceAtMost(50)) { out.append("&nbsp;") }
                        "text:tab" -> out.append("&emsp;")
                        "text:line-break" -> out.append("<br>")
                        "table:table" -> out.append("<table>")
                        "table:table-row" -> out.append("<tr>")
                        "table:table-cell" -> out.append("<td>")
                        "draw:image" -> out.append(imgTag(zip, p.attr("xlink:href")?.trimStart('.', '/')))
                    }
                }
                XmlPullParser.TEXT -> if (stack.isNotEmpty()) out.append(Html.esc(p.text))
                XmlPullParser.END_TAG -> when (p.name) {
                    "style:style" -> cur[0] = null
                    "text:h", "text:p", "text:span" -> if (stack.isNotEmpty()) out.append(stack.removeAt(stack.size - 1))
                    "text:list-item" -> depthList--
                    "table:table" -> out.append("</table>")
                    "table:table-row" -> out.append("</tr>")
                    "table:table-cell" -> out.append("</td>")
                }
            }
        }
        return Rendered(listOf(Html.page(pal, "<div class=\"paper\">$out</div>")))
    }

    // ---------- Spreadsheets ----------
    fun colName(i: Int): String {
        var n = i + 1; val sb = StringBuilder()
        while (n > 0) { val r = (n - 1) % 26; sb.insert(0, ('A' + r)); n = (n - 1) / 26 }
        return sb.toString()
    }

    private fun colIndex(ref: String): Int {
        var n = 0
        for (ch in ref) { if (ch !in 'A'..'Z') break; n = n * 26 + (ch - 'A' + 1) }
        return n - 1
    }

    private val numRe = Regex("^-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?$")

    fun gridHtml(pal: Palette, rows: List<List<String>>, truncated: Boolean = false): String {
        if (rows.isEmpty()) return Html.page(pal, "<div class=\"empty\">—</div>", "grid")
        val cols = rows.maxOf { it.size }.coerceAtMost(MAX_COLS)
        val sb = StringBuilder("<div class=\"grid\"><table><tr><th></th>")
        for (c in 0 until cols) sb.append("<th>").append(colName(c)).append("</th>")
        sb.append("</tr>")
        rows.forEachIndexed { r, row ->
            sb.append("<tr><td class=\"rn\">").append(r + 1).append("</td>")
            for (c in 0 until cols) {
                val v = row.getOrNull(c) ?: ""
                if (v.isNotEmpty() && numRe.matches(v)) sb.append("<td class=\"num\">") else sb.append("<td>")
                sb.append(Html.esc(v)).append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table></div>")
        if (truncated) sb.append("<div class=\"empty\">…</div>")
        return Html.page(pal, sb.toString(), "grid")
    }

    private fun prettyNum(v: String): String {
        if (!numRe.matches(v)) return v
        val d = v.toDoubleOrNull() ?: return v
        if (d == Math.floor(d) && kotlin.math.abs(d) < 1e15) return d.toLong().toString()
        val s = String.format(java.util.Locale.US, "%.10g", d).trimEnd('0').trimEnd('.')
        return if (s.contains('e')) v else s
    }

    fun xlsx(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        val wb = zip["xl/workbook.xml"] ?: throw UnsupportedFile()
        val rel = rels(zip, "xl/_rels/workbook.xml.rels")
        val shared = ArrayList<String>()
        zip["xl/sharedStrings.xml"]?.let { ss ->
            val p = parser(ss); val cur = StringBuilder(); var inSi = false; var inRPh = false
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "si" -> { inSi = true; cur.setLength(0) }
                        "rPh" -> inRPh = true
                        "t" -> if (inSi && !inRPh) cur.append(p.nextText())
                    }
                    XmlPullParser.END_TAG -> when (p.name) { "si" -> { shared += cur.toString(); inSi = false }; "rPh" -> inRPh = false }
                }
            }
        }
        val sheets = ArrayList<Pair<String, String>>()
        val p = parser(wb)
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "sheet") {
                val id = p.attr("r:id") ?: continue
                rel[id]?.let { sheets += (p.attr("name") ?: "Sheet") to it }
            }
        }
        if (sheets.isEmpty()) throw UnsupportedFile()
        val pages = sheets.map { (_, path) ->
            val bytes = zip[path]
            if (bytes == null) gridHtml(pal, emptyList()) else {
                val rows = ArrayList<MutableList<String>>()
                val sp = parser(bytes)
                var rowIdx = -1; var col = 0; var type = ""; var value = StringBuilder(); var inC = false; var truncated = false
                loop@ while (sp.next() != XmlPullParser.END_DOCUMENT) {
                    when (sp.eventType) {
                        XmlPullParser.START_TAG -> when (sp.name) {
                            "row" -> {
                                rowIdx = (sp.attr("r")?.toIntOrNull()?.minus(1)) ?: (rowIdx + 1)
                                if (rowIdx >= MAX_ROWS) { truncated = true; break@loop }
                                col = 0
                            }
                            "c" -> { inC = true; type = sp.attr("t") ?: ""; value = StringBuilder(); sp.attr("r")?.let { col = colIndex(it) } }
                            "v" -> if (inC) value.append(sp.nextText())
                            "t" -> if (inC) value.append(sp.nextText())
                        }
                        XmlPullParser.END_TAG -> if (sp.name == "c") {
                            inC = false
                            var v = value.toString()
                            v = when (type) {
                                "s" -> shared.getOrNull(v.toIntOrNull() ?: -1) ?: ""
                                "b" -> if (v == "1") "TRUE" else "FALSE"
                                "str", "inlineStr", "e" -> v
                                else -> prettyNum(v)
                            }
                            if (v.isNotEmpty() && col in 0 until MAX_COLS && rowIdx >= 0) {
                                while (rows.size <= rowIdx) rows.add(ArrayList())
                                val r = rows[rowIdx]
                                while (r.size <= col) r += ""
                                r[col] = v
                            }
                            col++
                        }
                    }
                }
                gridHtml(pal, rows, truncated)
            }
        }
        return Rendered(pages, sheets.map { it.first }, Rendered.Mode.TABS)
    }

    fun ods(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        val content = zip["content.xml"] ?: throw UnsupportedFile()
        val names = ArrayList<String>(); val pages = ArrayList<String>()
        val p = parser(content)
        var rows = ArrayList<MutableList<String>>()
        var row: MutableList<String>? = null
        var pendingRows = 0; var pendingCells = 0
        var cellRepeat = 1; var rowRepeat = 1
        var cellText = StringBuilder(); var inCell = false; var paraCount = 0; var truncated = false
        var value: String? = null
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "table:table" -> { names += p.attr("table:name") ?: "Sheet"; rows = ArrayList(); pendingRows = 0; truncated = false }
                    "table:table-row" -> { row = ArrayList(); pendingCells = 0; rowRepeat = p.attr("table:number-rows-repeated")?.toIntOrNull() ?: 1 }
                    "table:table-cell", "table:covered-table-cell" -> {
                        inCell = true; cellText = StringBuilder(); paraCount = 0
                        cellRepeat = p.attr("table:number-columns-repeated")?.toIntOrNull() ?: 1
                        value = p.attr("office:value")
                    }
                    "text:p" -> if (inCell) { if (paraCount++ > 0) cellText.append('\n') }
                    "text:s" -> if (inCell) cellText.append(' ')
                }
                XmlPullParser.TEXT -> if (inCell) cellText.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "table:table-cell", "table:covered-table-cell" -> {
                        inCell = false
                        val r = row ?: continue
                        val t = cellText.toString().ifEmpty { value?.let { prettyNum(it) } ?: "" }
                        if (t.isEmpty()) pendingCells += cellRepeat else {
                            repeat(pendingCells.coerceAtMost(MAX_COLS)) { if (r.size < MAX_COLS) r += "" }
                            pendingCells = 0
                            repeat(cellRepeat.coerceAtMost(MAX_COLS)) { if (r.size < MAX_COLS) r += t }
                        }
                    }
                    "table:table-row" -> {
                        val r = row ?: continue
                        if (r.isEmpty()) pendingRows += rowRepeat else {
                            repeat(pendingRows) { if (rows.size < MAX_ROWS) rows.add(ArrayList()) }
                            pendingRows = 0
                            repeat(rowRepeat.coerceAtMost(MAX_ROWS)) { if (rows.size < MAX_ROWS) rows.add(ArrayList(r)) else truncated = true }
                        }
                        row = null
                    }
                    "table:table" -> pages += gridHtml(pal, rows, truncated)
                }
            }
        }
        if (pages.isEmpty()) throw UnsupportedFile()
        return Rendered(pages, names, Rendered.Mode.TABS)
    }

    fun csv(text: String, name: String, pal: Palette, truncated: Boolean): Rendered {
        val first = text.lineSequence().firstOrNull() ?: ""
        val delim = if (Kind.ext(name) == "tsv") '\t' else listOf(',', ';', '\t', '|').maxByOrNull { d -> first.count { it == d } } ?: ','
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>(); val cell = StringBuilder(); var q = false; var i = 0
        while (i < text.length && rows.size < MAX_ROWS) {
            val ch = text[i]
            if (q) {
                if (ch == '"') { if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ } else q = false } else cell.append(ch)
            } else when (ch) {
                '"' -> q = true
                delim -> { row += cell.toString(); cell.setLength(0) }
                '\r' -> {}
                '\n' -> { row += cell.toString(); cell.setLength(0); rows += row; row = ArrayList() }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        return Rendered(listOf(gridHtml(pal, rows, rows.size >= MAX_ROWS)), notice = if (truncated) R.string.too_large else null)
    }

    // ---------- Presentations ----------
    fun pptx(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        runCatching { Pptx.render(zip, pal, { rels(zip, it) }, { b, t -> resolve(b, t) }) }.getOrNull()?.let { return it }
        return pptxSimple(zip, pal)
    }

    private fun pptxSimple(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        val pres = zip["ppt/presentation.xml"] ?: throw UnsupportedFile()
        val rel = rels(zip, "ppt/_rels/presentation.xml.rels")
        val slides = ArrayList<String>()
        val p = parser(pres)
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "p:sldId") p.attr("r:id")?.let { rel[it] }?.let { slides += it }
        }
        if (slides.isEmpty()) throw UnsupportedFile()
        val notes = ArrayList<String>()
        val pages = slides.map { path ->
            val srel = rels(zip, path.substringBeforeLast('/') + "/_rels/" + path.substringAfterLast('/') + ".rels")
            notes += runCatching { srel.values.firstOrNull { it.contains("notesSlide") }?.let { notesText(zip[it]) } }.getOrNull() ?: ""
            val bytes = zip[path] ?: return@map Html.page(pal, "<div class=\"slide\"></div>", "slides")
            val out = StringBuilder()
            val sp = parser(bytes)
            var phType = ""; var inSp = false; var para = StringBuilder(); var b = false; var i = false; var sz = 0
            var inTbl = false
            while (sp.next() != XmlPullParser.END_DOCUMENT) {
                when (sp.eventType) {
                    XmlPullParser.START_TAG -> when (sp.name) {
                        "p:sp" -> { inSp = true; phType = "none" }
                        "p:ph" -> phType = sp.attr("type") ?: "body"
                        "a:tbl" -> { inTbl = true; out.append("<table>") }
                        "a:tr" -> out.append("<tr>")
                        "a:tc" -> out.append("<td>")
                        "a:p" -> para = StringBuilder()
                        "a:rPr" -> { b = sp.attr("b") == "1"; i = sp.attr("i") == "1"; sz = sp.attr("sz")?.toIntOrNull() ?: 0 }
                        "a:r" -> { b = false; i = false; sz = 0 }
                        "a:t" -> {
                            val t = Html.esc(sp.nextText())
                            val css = buildString {
                                if (b) append("font-weight:bold;"); if (i) append("font-style:italic;")
                                if (sz in 1000..6000 && !phType.contains("itle")) append("font-size:").append((sz / 100 * 0.75).toInt().coerceIn(11, 32)).append("px;")
                            }
                            if (css.isEmpty()) para.append(t) else para.append("<span style=\"$css\">").append(t).append("</span>")
                        }
                        "a:br" -> para.append("<br>")
                        "a:blip" -> sp.attr("r:embed")?.let { out.append("<p>").append(imgTag(zip, srel[it])).append("</p>") }
                    }
                    XmlPullParser.END_TAG -> when (sp.name) {
                        "p:sp" -> inSp = false
                        "a:tbl" -> { inTbl = false; out.append("</table>") }
                        "a:tr" -> out.append("</tr>")
                        "a:tc" -> out.append("</td>")
                        "a:p" -> if (para.isNotEmpty()) {
                            when {
                                inTbl -> out.append(para).append("<br>")
                                phType == "title" || phType == "ctrTitle" -> out.append("<h2>").append(para).append("</h2>")
                                phType == "body" || phType == "obj" -> out.append("<p>•&nbsp;&nbsp;").append(para).append("</p>")
                                else -> out.append("<p>").append(para).append("</p>")
                            }
                        }
                    }
                }
            }
            if (inSp) Unit
            Html.page(pal, "<div class=\"slide\">$out</div>", "slides")
        }
        return Rendered(pages, mode = Rendered.Mode.PAGED, notes = notes, deck = deckOf(pal, pages))
    }

    /** All slides one below the other (vertical scroll, like Google Slides). */
    private fun deckOf(pal: Palette, pages: List<String>): String {
        val sb = StringBuilder()
        pages.forEachIndexed { i, h ->
            val body = h.substringAfter("<body", "").substringAfter('>').substringBeforeLast("</body>")
            sb.append("<div class=\"pwrap\" id=\"s$i\">").append(body).append("<div class=\"pnum\">").append(i + 1).append("</div></div>")
        }
        return Html.page(pal, sb.toString(), "slides deckview")
    }

    /** Speaker notes: text of the body placeholder on a notes slide. */
    private fun notesText(bytes: ByteArray?): String {
        bytes ?: return ""
        val p = parser(bytes)
        val out = StringBuilder(); var ph = ""; var para = StringBuilder()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "p:sp" -> ph = ""
                    "p:ph" -> ph = p.attr("type") ?: "body"
                    "a:p" -> para = StringBuilder()
                    "a:t" -> if (ph == "body") para.append(p.nextText())
                }
                XmlPullParser.END_TAG -> if (p.name == "a:p" && ph == "body" && para.isNotBlank()) out.append(para.trim()).append('\n')
            }
        }
        return out.toString().trim()
    }

    fun odp(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        val content = zip["content.xml"] ?: throw UnsupportedFile()
        val pages = ArrayList<String>()
        val p = parser(content)
        var out = StringBuilder(); var inPage = false; var para: StringBuilder? = null; var cls = ""; var inNotes = false
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "draw:page" -> { inPage = true; out = StringBuilder() }
                    "presentation:notes" -> inNotes = true
                    "draw:frame" -> cls = p.attr("presentation:class") ?: ""
                    "text:p", "text:h" -> if (inPage && !inNotes) para = StringBuilder()
                    "text:s" -> para?.append(' ')
                    "text:line-break" -> para?.append("<br>")
                    "draw:image" -> if (inPage && !inNotes) out.append("<p>").append(imgTag(zip, p.attr("xlink:href")?.trimStart('.', '/'))).append("</p>")
                }
                XmlPullParser.TEXT -> para?.append(Html.esc(p.text))
                XmlPullParser.END_TAG -> when (p.name) {
                    "text:p", "text:h" -> para?.let {
                        if (it.isNotEmpty()) out.append(if (cls == "title") "<h2>$it</h2>" else if (cls == "outline") "<p>•&nbsp;&nbsp;$it</p>" else "<p>$it</p>")
                        para = null
                    }
                    "presentation:notes" -> inNotes = false
                    "draw:page" -> { inPage = false; pages += Html.page(pal, "<div class=\"slide\">$out</div>", "slides") }
                }
            }
        }
        if (pages.isEmpty()) throw UnsupportedFile()
        return Rendered(pages, mode = Rendered.Mode.PAGED, deck = deckOf(pal, pages))
    }

    // ---------- RTF ----------
    fun rtf(src: String, pal: Palette): Rendered {
        val out = StringBuilder("<p>")
        data class St(var b: Boolean = false, var i: Boolean = false, var u: Boolean = false, var skip: Boolean = false, var uc: Int = 1)
        val stack = ArrayList<St>(); var st = St()
        var open = ""
        fun span() {
            val css = buildString { if (st.b) append("font-weight:bold;"); if (st.i) append("font-style:italic;"); if (st.u) append("text-decoration:underline;") }
            if (css != open) { if (open.isNotEmpty()) out.append("</span>"); if (css.isNotEmpty()) out.append("<span style=\"$css\">"); open = css }
        }
        fun text(s: String) { if (!st.skip) { span(); out.append(Html.esc(s)) } }
        val skipDest = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer", "headerl", "headerr", "footerl", "footerr",
            "object", "themedata", "colorschememapping", "datastore", "latentstyles", "listtable", "listoverridetable", "rsidtbl", "generator", "xmlnstbl", "fldinst", "bkmkstart", "bkmkend")
        var i = 0; var skipChars = 0
        val n = src.length
        while (i < n) {
            val ch = src[i]
            when (ch) {
                '{' -> { stack += st.copy(); i++ }
                '}' -> { st = if (stack.isNotEmpty()) stack.removeAt(stack.size - 1) else St(); i++ }
                '\\' -> {
                    i++
                    if (i >= n) break
                    val c = src[i]
                    when {
                        c == '\\' || c == '{' || c == '}' -> { if (skipChars > 0) skipChars-- else text(c.toString()); i++ }
                        c == '\'' -> {
                            val hex = src.substring(i + 1, minOf(i + 3, n)); i += 3
                            if (skipChars > 0) skipChars-- else hex.toIntOrNull(16)?.let { text(String(byteArrayOf(it.toByte()), charset("windows-1252"))) }
                        }
                        c == '*' -> { st.skip = true; i++ }
                        c == '~' -> { text("\u00A0"); i++ }
                        c == '-' || c == '_' -> i++
                        c == '\n' || c == '\r' -> { if (!st.skip) out.append("</p><p>"); i++ }
                        c.isLetter() -> {
                            val s = i
                            while (i < n && src[i].isLetter()) i++
                            val word = src.substring(s, i)
                            val ps = i
                            if (i < n && (src[i] == '-' || src[i].isDigit())) { i++; while (i < n && src[i].isDigit()) i++ }
                            val param = src.substring(ps, i).toIntOrNull()
                            if (i < n && src[i] == ' ') i++
                            when (word) {
                                "par", "sect" -> if (!st.skip) { if (open.isNotEmpty()) { out.append("</span>"); open = "" }; out.append("</p><p>") }
                                "line" -> if (!st.skip) out.append("<br>")
                                "tab" -> text("\u2003")
                                "cell" -> text("  ")
                                "b" -> st.b = param != 0
                                "i" -> st.i = param != 0
                                "ul" -> st.u = param != 0
                                "ulnone" -> st.u = false
                                "plain" -> { st.b = false; st.i = false; st.u = false }
                                "uc" -> st.uc = param ?: 1
                                "u" -> { param?.let { v -> text((if (v < 0) v + 65536 else v).toChar().toString()) }; skipChars = st.uc }
                                "bullet" -> text("•")
                                "emdash" -> text("—"); "endash" -> text("–")
                                "lquote" -> text("‘"); "rquote" -> text("’"); "ldblquote" -> text("“"); "rdblquote" -> text("”")
                                else -> if (word in skipDest) st.skip = true
                            }
                        }
                        else -> i++
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (skipChars > 0) { skipChars--; i++ } else {
                        val s = i
                        while (i < n && src[i] != '\\' && src[i] != '{' && src[i] != '}' && src[i] != '\r' && src[i] != '\n') i++
                        text(src.substring(s, i))
                    }
                }
            }
        }
        if (open.isNotEmpty()) out.append("</span>")
        out.append("</p>")
        return Rendered(listOf(Html.page(pal, "<div class=\"paper\">$out</div>")))
    }

    // ---------- Text ----------
    fun text(raw: String, kind: Kind, pal: Palette, truncated: Boolean, name: String = "",
             wrapLines: Boolean = Prefs.wrapText, lineNumbers: Boolean = Prefs.lineNumbers): Rendered {
        val body = when (kind) {
            Kind.JSON -> highlightJson(runCatching {
                when (val v = JSONTokener(raw.trim()).nextValue()) { is JSONObject -> v.toString(2); is JSONArray -> v.toString(2); else -> raw }
            }.getOrDefault(raw).replace("\\/", "/"))
            Kind.XML, Kind.SVG -> highlightXml(raw)
            Kind.CODE -> highlightCode(raw, Kind.ext(name))
            else -> Html.esc(raw)
        }
        if (raw.isEmpty()) return Rendered(listOf(Html.page(pal, "<div class=\"empty\">—</div>", "text")))
        val ws = if (wrapLines && !lineNumbers) "pre-wrap" else "pre"
        val font = if (kind == Kind.TXT) "font-family:sans-serif;font-size:15px;" else ""
        val pre = if (lineNumbers) {
            val n = raw.count { it == '\n' } + 1
            val gutter = StringBuilder(n * 5); for (i in 1..n) gutter.append(i).append('\n')
            "<div style=\"display:flex;overflow-x:auto\"><pre class=\"c\" style=\"white-space:pre;text-align:right;padding-right:12px;margin-right:12px;border-right:1px solid ${pal.border};user-select:none;$font\">$gutter</pre><pre style=\"white-space:pre;$font\">$body</pre></div>"
        } else "<pre style=\"white-space:$ws;${if (ws == "pre") "overflow-x:auto;" else ""}$font\">$body</pre>"
        val wrap = if (kind == Kind.TXT) "<div class=\"paper\">$pre</div>" else "<div class=\"code\">$pre</div>"
        return Rendered(listOf(Html.page(pal, wrap, "text")), notice = if (truncated) R.string.too_large else null)
    }

    private val hashComment = setOf("py", "sh", "yaml", "yml", "ini", "cfg", "conf", "properties", "toml", "rb", "env", "gitignore")
    private val keywords = setOf(
        "fun", "val", "var", "class", "object", "interface", "if", "else", "when", "for", "while", "do", "return", "break", "continue",
        "import", "package", "public", "private", "protected", "internal", "static", "final", "const", "override", "abstract", "open",
        "new", "this", "super", "null", "true", "false", "try", "catch", "finally", "throw", "throws", "extends", "implements", "enum",
        "def", "lambda", "from", "as", "in", "is", "not", "and", "or", "None", "True", "False", "self", "pass", "with", "yield", "async", "await",
        "function", "let", "typeof", "instanceof", "export", "default", "switch", "case", "void", "int", "long", "float", "double", "char",
        "bool", "boolean", "string", "struct", "impl", "fn", "mut", "pub", "use", "mod", "match", "trait", "where", "type", "func", "go",
        "select", "insert", "update", "delete", "create", "table", "where", "join", "on", "group", "by", "order", "into", "values",
        "SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "WHERE", "JOIN", "ON", "GROUP", "BY", "ORDER", "INTO", "VALUES", "FROM", "AS", "AND", "OR", "NOT"
    )

    /** Lightweight highlighter: comments, strings, numbers and common keywords. */
    private fun highlightCode(s: String, ext: String): String {
        if (ext in setOf("md", "markdown", "log", "srt", "vtt", "")) return Html.esc(s)
        val line = if (ext in hashComment) "#[^\n]*" else if (ext == "sql") "--[^\n]*" else "//[^\n]*"
        val re = Regex("(/\\*[\\s\\S]*?\\*/|$line)|(\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*')|\\b(\\d+(?:\\.\\d+)?)\\b|\\b([A-Za-z_]\\w*)\\b")
        val sb = StringBuilder(s.length + s.length / 4); var last = 0
        for (m in re.findAll(s)) {
            val g4 = m.groups[4]
            if (g4 != null && g4.value !in keywords) continue
            sb.append(Html.esc(s.substring(last, m.range.first)))
            val cls = when { m.groups[1] != null -> "c"; m.groups[2] != null -> "s"; m.groups[3] != null -> "t"; else -> "k" }
            sb.append("<span class=\"").append(cls).append("\">").append(Html.esc(m.value)).append("</span>")
            last = m.range.last + 1
        }
        sb.append(Html.esc(s.substring(last)))
        return sb.toString()
    }

    private fun highlightJson(s: String): String {
        val re = Regex("(\"(?:\\\\.|[^\"\\\\])*\")(\\s*:)?|\\b(true|false|null)\\b|(-?\\d+(?:\\.\\d+)?(?:[eE][-+]?\\d+)?)")
        val sb = StringBuilder(); var last = 0
        for (m in re.findAll(s)) {
            sb.append(Html.esc(s.substring(last, m.range.first)))
            when {
                m.groups[1] != null -> sb.append("<span class=\"").append(if (m.groups[2] != null) "k" else "s").append("\">").append(Html.esc(m.groups[1]!!.value)).append("</span>").append(m.groups[2]?.value ?: "")
                m.groups[3] != null -> sb.append("<span class=\"t\">").append(m.value).append("</span>")
                else -> sb.append("<span class=\"t\">").append(m.value).append("</span>")
            }
            last = m.range.last + 1
        }
        sb.append(Html.esc(s.substring(last)))
        return sb.toString()
    }

    private fun highlightXml(s: String): String {
        val e = Html.esc(s)
        return e.replace(Regex("&lt;!--[\\s\\S]*?--&gt;")) { "<span class=\"c\">${it.value}</span>" }
            .replace(Regex("(&lt;/?)([\\w:.-]+)")) { "${it.groupValues[1]}<span class=\"k\">${it.groupValues[2]}</span>" }
            .replace(Regex("(\\s[\\w:.-]+=)(&quot;[^&]*?&quot;)")) { "${it.groupValues[1]}<span class=\"s\">${it.groupValues[2]}</span>" }
    }
}
