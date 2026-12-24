package com.fileopener.icc

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** Minimal OLE2 compound file reader for legacy .doc, .xls and .ppt files. */
class Cfb(private val data: ByteArray) {
    private val bb: ByteBuffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    private val secSize: Int
    private val miniSize: Int
    private val miniCutoff: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private val entries = HashMap<String, Pair<Int, Long>>()
    private var miniStream: ByteArray = ByteArray(0)

    init {
        val magic = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
        if (data.size < 512 || (0 until 8).any { data[it] != magic[it] }) throw UnsupportedFile()
        secSize = 1 shl bb.getShort(0x1E).toInt()
        miniSize = 1 shl bb.getShort(0x20).toInt()
        val numFat = bb.getInt(0x2C)
        val dirStart = bb.getInt(0x30)
        miniCutoff = bb.getInt(0x38)
        val miniFatStart = bb.getInt(0x3C)
        var difatSec = bb.getInt(0x44)
        val fatSecs = ArrayList<Int>()
        for (k in 0 until 109) { val s = bb.getInt(0x4C + k * 4); if (s >= 0) fatSecs += s }
        var guard = 0
        while (difatSec >= 0 && fatSecs.size < numFat && guard++ < 10000) {
            val off = offset(difatSec)
            for (k in 0 until secSize / 4 - 1) { val s = bb.getInt(off + k * 4); if (s >= 0) fatSecs += s }
            difatSec = bb.getInt(off + secSize - 4)
        }
        fat = IntArray(fatSecs.size * secSize / 4)
        fatSecs.forEachIndexed { idx, s -> val off = offset(s); for (k in 0 until secSize / 4) if (off + k * 4 + 4 <= data.size) fat[idx * secSize / 4 + k] = bb.getInt(off + k * 4) }
        val mf = if (miniFatStart >= 0) chain(miniFatStart, Long.MAX_VALUE) else ByteArray(0)
        val mbb = ByteBuffer.wrap(mf).order(ByteOrder.LITTLE_ENDIAN)
        miniFat = IntArray(mf.size / 4) { mbb.getInt(it * 4) }
        val dir = chain(dirStart, Long.MAX_VALUE)
        val dbb = ByteBuffer.wrap(dir).order(ByteOrder.LITTLE_ENDIAN)
        var i = 0
        while (i + 128 <= dir.size) {
            val nameLen = dbb.getShort(i + 0x40).toInt()
            val type = dir[i + 0x42].toInt()
            if (nameLen in 2..64 && (type == 1 || type == 2 || type == 5)) {
                val name = String(dir, i, nameLen - 2, Charsets.UTF_16LE)
                val start = dbb.getInt(i + 0x74)
                val size = dbb.getInt(i + 0x78).toLong() and 0xFFFFFFFFL
                if (type == 5) miniStream = if (start >= 0) chain(start, size) else ByteArray(0)
                else if (type == 2 && !entries.containsKey(name)) entries[name] = start to size
            }
            i += 128
        }
    }

    private fun offset(sec: Int) = (sec + 1) * secSize

    private fun chain(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start; var guard = 0
        while (s >= 0 && guard++ < 2_000_000) {
            val off = offset(s)
            if (off + secSize > data.size) { if (off < data.size) out.write(data, off, data.size - off); break }
            out.write(data, off, secSize)
            if (out.size() >= size) break
            s = if (s < fat.size) fat[s] else -2
        }
        val b = out.toByteArray()
        return if (size < b.size) b.copyOf(size.toInt()) else b
    }

    private fun miniChain(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start; var guard = 0
        while (s >= 0 && guard++ < 2_000_000) {
            val off = s * miniSize
            if (off + miniSize > miniStream.size) break
            out.write(miniStream, off, miniSize)
            if (out.size() >= size) break
            s = if (s < miniFat.size) miniFat[s] else -2
        }
        val b = out.toByteArray()
        return if (size < b.size) b.copyOf(size.toInt()) else b
    }

    fun stream(name: String): ByteArray? {
        val (start, size) = entries[name] ?: return null
        return if (size < miniCutoff) miniChain(start, size) else chain(start, size)
    }
}

object Legacy {
    private val cp1252: Charset = Charset.forName("windows-1252")

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun i32(b: ByteArray, o: Int) = u16(b, o) or (u16(b, o + 2) shl 16)

    // ---------- DOC ----------
    fun doc(data: ByteArray, pal: Palette): Rendered {
        val cfb = Cfb(data)
        val wd = cfb.stream("WordDocument") ?: throw UnsupportedFile()
        if (wd.size < 0x200) throw UnsupportedFile()
        val flags = u16(wd, 0x0A)
        if (flags and 0x0100 != 0) throw UnsupportedFile() // encrypted
        val table = cfb.stream(if (flags and 0x0200 != 0) "1Table" else "0Table") ?: throw UnsupportedFile()
        val fcClx = i32(wd, 0x01A2); val lcbClx = i32(wd, 0x01A6)
        val sb = StringBuilder()
        if (lcbClx > 0 && fcClx >= 0 && fcClx + lcbClx <= table.size) {
            var p = fcClx
            while (p < fcClx + lcbClx && table[p].toInt() == 1) p += 3 + u16(table, p + 1)
            if (p < fcClx + lcbClx && table[p].toInt() == 2) {
                val lcb = i32(table, p + 1); val plc = p + 5
                val n = (lcb - 4) / 12
                for (k in 0 until n) {
                    val cpStart = i32(table, plc + k * 4); val cpEnd = i32(table, plc + (k + 1) * 4)
                    val pcd = plc + (n + 1) * 4 + k * 8
                    var fc = i32(table, pcd + 2)
                    val compressed = fc and 0x40000000 != 0
                    val len = (cpEnd - cpStart).coerceAtLeast(0)
                    if (compressed) {
                        fc = (fc and 0x3FFFFFFF) / 2
                        if (fc + len <= wd.size) sb.append(String(wd, fc, len, cp1252))
                    } else if (fc + len * 2 <= wd.size) sb.append(String(wd, fc, len * 2, Charsets.UTF_16LE))
                }
            }
        }
        if (sb.isEmpty()) {
            val min = i32(wd, 0x18); val max = i32(wd, 0x1C)
            if (min in 0 until max && max <= wd.size) sb.append(String(wd, min, max - min, cp1252))
        }
        return Rendered(listOf(Html.page(pal, "<div class=\"paper\">${paragraphs(cleanWord(sb.toString()))}</div>")), notice = R.string.legacy_note)
    }

    private fun cleanWord(s: String): String {
        val out = StringBuilder(); var field = 0; val inInstr = ArrayList<Boolean>()
        for (ch in s) {
            when (ch) {
                '\u0013' -> { field++; inInstr += true }
                '\u0014' -> if (inInstr.isNotEmpty()) inInstr[inInstr.size - 1] = false
                '\u0015' -> { if (field > 0) field--; if (inInstr.isNotEmpty()) inInstr.removeAt(inInstr.size - 1) }
                else -> if (inInstr.none { it }) when (ch) {
                    '\r', '\u000C' -> out.append('\n')
                    '\u0007' -> out.append('\t')
                    '\u000B' -> out.append('\n')
                    '\u0001', '\u0008', '\u0002', '\u0005' -> {}
                    else -> if (ch >= ' ' || ch == '\t') out.append(ch)
                }
            }
        }
        return out.toString()
    }

    private fun paragraphs(s: String): String =
        s.split('\n').joinToString("") { line -> if (line.isBlank()) "<p>&nbsp;</p>" else "<p>" + Html.esc(line).replace("\t", " &emsp; ") + "</p>" }

    // ---------- XLS (BIFF8) ----------
    fun xls(data: ByteArray, pal: Palette): Rendered {
        val cfb = Cfb(data)
        val wb = cfb.stream("Workbook") ?: cfb.stream("Book") ?: throw UnsupportedFile()
        // collect records
        class Rec(val type: Int, val off: Int, val len: Int)
        val recs = ArrayList<Rec>()
        var p = 0
        while (p + 4 <= wb.size) {
            val t = u16(wb, p); val l = u16(wb, p + 2)
            if (p + 4 + l > wb.size) break
            recs += Rec(t, p + 4, l); p += 4 + l
        }
        if (recs.any { it.type == 0x2F }) throw UnsupportedFile() // FILEPASS, encrypted
        val sst = ArrayList<String>()
        val sheetNames = ArrayList<Pair<Int, String>>()
        recs.forEachIndexed { idx, r ->
            when (r.type) {
                0x85 -> {
                    val pos = i32(wb, r.off)
                    val cch = wb[r.off + 6].toInt() and 0xFF; val hi = wb[r.off + 7].toInt() and 1
                    val name = if (hi == 1) String(wb, r.off + 8, cch * 2, Charsets.UTF_16LE) else String(wb, r.off + 8, cch, cp1252)
                    if (wb[r.off + 5].toInt() == 0) sheetNames += pos to name
                }
                0xFC -> {
                    // gather SST + CONTINUE segments
                    val segs = arrayListOf(r)
                    var k = idx + 1
                    while (k < recs.size && recs[k].type == 0x3C) { segs += recs[k]; k++ }
                    readSst(wb, segs.map { it.off to it.len }, sst)
                }
            }
        }
        if (sheetNames.isEmpty()) throw UnsupportedFile()
        val pages = sheetNames.map { (pos, _) ->
            val rows = HashMap<Int, HashMap<Int, String>>()
            var q = pos; var depth = 0; var lastFormula: Pair<Int, Int>? = null
            fun put(r: Int, c: Int, v: String) { if (r < 3000 && c < 200 && v.isNotEmpty()) rows.getOrPut(r) { HashMap() }[c] = v }
            while (q + 4 <= wb.size) {
                val t = u16(wb, q); val l = u16(wb, q + 2); val o = q + 4
                if (o + l > wb.size) break
                when (t) {
                    0x809 -> depth++
                    0x0A -> { depth--; if (depth <= 0) break }
                    0xFD -> if (l >= 10) put(u16(wb, o), u16(wb, o + 2), sst.getOrNull(i32(wb, o + 6)) ?: "")
                    0x203 -> if (l >= 14) put(u16(wb, o), u16(wb, o + 2), num(ByteBuffer.wrap(wb, o + 6, 8).order(ByteOrder.LITTLE_ENDIAN).double))
                    0x27E -> if (l >= 10) put(u16(wb, o), u16(wb, o + 2), num(rk(i32(wb, o + 6))))
                    0xBD -> {
                        val r = u16(wb, o); var c = u16(wb, o + 2); var x = o + 4
                        while (x + 6 <= o + l - 2) { put(r, c, num(rk(i32(wb, x + 2)))); x += 6; c++ }
                    }
                    0x204 -> if (l >= 8) {
                        val r = u16(wb, o); val c = u16(wb, o + 2); val cch = u16(wb, o + 6)
                        val hi = if (l > 8 + cch) wb[o + 8].toInt() and 1 else 0
                        val s = if (hi == 1) String(wb, o + 9, minOf(cch * 2, l - 9), Charsets.UTF_16LE) else String(wb, o + 9, minOf(cch, l - 9).coerceAtLeast(0), cp1252)
                        put(r, c, s)
                    }
                    0x06 -> if (l >= 14) {
                        val r = u16(wb, o); val c = u16(wb, o + 2)
                        val isNum = !(wb[o + 12] == 0xFF.toByte() && wb[o + 13] == 0xFF.toByte())
                        if (isNum) { put(r, c, num(ByteBuffer.wrap(wb, o + 6, 8).order(ByteOrder.LITTLE_ENDIAN).double)); lastFormula = null }
                        else {
                            when (wb[o + 6].toInt()) { 0 -> lastFormula = r to c; 1 -> put(r, c, if (wb[o + 8].toInt() != 0) "TRUE" else "FALSE") }
                        }
                    }
                    0x207 -> lastFormula?.let { (r, c) ->
                        val cch = u16(wb, o); val hi = wb[o + 2].toInt() and 1
                        put(r, c, if (hi == 1) String(wb, o + 3, minOf(cch * 2, l - 3), Charsets.UTF_16LE) else String(wb, o + 3, minOf(cch, l - 3), cp1252))
                        lastFormula = null
                    }
                    0x205 -> if (l >= 8) { if (wb[o + 7].toInt() == 0) put(u16(wb, o), u16(wb, o + 2), if (wb[o + 6].toInt() != 0) "TRUE" else "FALSE") }
                }
                q = o + l
            }
            val maxRow = rows.keys.maxOrNull() ?: -1
            val list = (0..maxRow).map { r -> val m = rows[r]; if (m == null) emptyList() else { val mc = m.keys.max(); (0..mc).map { m[it] ?: "" } } }
            Office.gridHtml(pal, list)
        }
        return Rendered(pages, sheetNames.map { it.second }, Rendered.Mode.TABS, R.string.legacy_note)
    }

    private fun rk(v: Int): Double {
        val d = if (v and 2 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
        return if (v and 1 != 0) d / 100 else d
    }

    private fun num(d: Double): String =
        if (d == Math.floor(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString()
        else String.format(java.util.Locale.US, "%.10g", d).let { if (it.contains('e')) d.toString() else it.trimEnd('0').trimEnd('.') }

    private fun readSst(b: ByteArray, segs: List<Pair<Int, Int>>, out: MutableList<String>) {
        var seg = 0
        var pos = segs[0].first + 8
        var end = segs[0].first + segs[0].second
        val total = i32(b, segs[0].first + 4)
        fun next(): Boolean { seg++; if (seg >= segs.size) return false; pos = segs[seg].first; end = pos + segs[seg].second; return true }
        fun ensure(n: Int): Boolean { while (pos + n > end) { if (pos < end) return true; if (!next()) return false }; return true }
        try {
            for (s in 0 until total) {
                if (pos >= end && !next()) return
                if (!ensure(3)) return
                val cch = u16(b, pos); var flags = b[pos + 2].toInt(); pos += 3
                var runs = 0; var ext = 0
                if (flags and 8 != 0) { runs = u16(b, pos); pos += 2 }
                if (flags and 4 != 0) { ext = i32(b, pos); pos += 4 }
                val sb = StringBuilder(); var left = cch
                while (left > 0) {
                    if (pos >= end) { if (!next()) return; flags = b[pos].toInt(); pos++ }
                    val wide = flags and 1 != 0
                    val avail = (end - pos) / (if (wide) 2 else 1)
                    val take = minOf(left, avail)
                    sb.append(if (wide) String(b, pos, take * 2, Charsets.UTF_16LE) else String(b, pos, take, cp1252))
                    pos += take * (if (wide) 2 else 1); left -= take
                }
                out += sb.toString()
                var skip = runs * 4 + ext
                while (skip > 0) { if (pos >= end && !next()) return; val t = minOf(skip, end - pos); pos += t; skip -= t }
            }
        } catch (_: Exception) { }
    }

    // ---------- PPT ----------
    fun ppt(data: ByteArray, pal: Palette): Rendered {
        val cfb = Cfb(data)
        val s = cfb.stream("PowerPoint Document") ?: throw UnsupportedFile()
        val slides = ArrayList<MutableList<String>>()
        var inSlideList = 0
        fun walk(start: Int, end: Int, listDepth: Boolean) {
            var p = start
            while (p + 8 <= end) {
                val verInst = u16(s, p); val type = u16(s, p + 2); val len = i32(s, p + 4)
                val body = p + 8
                if (len < 0 || body + len > end) break
                val isContainer = verInst and 0xF == 0xF
                when {
                    type == 0x0FF0 && isContainer -> { val inst = verInst shr 4; if (inst == 0) { inSlideList++; walk(body, body + len, true); inSlideList-- } }
                    type == 0x03F3 && listDepth -> slides.add(ArrayList())
                    (type == 0x0FA0 || type == 0x0FA8) && listDepth && slides.isNotEmpty() -> {
                        val t = if (type == 0x0FA0) String(s, body, len, Charsets.UTF_16LE) else String(s, body, len, cp1252)
                        slides.last() += t
                    }
                    isContainer -> walk(body, body + len, listDepth)
                }
                p = body + len
            }
        }
        walk(0, s.size, false)
        val filled = slides.filter { it.isNotEmpty() }
        if (filled.isEmpty()) {
            // fallback: any text atoms
            val all = ArrayList<String>()
            var p = 0
            while (p + 8 <= s.size) {
                val type = u16(s, p + 2); val len = i32(s, p + 4)
                if (len < 0) break
                if ((type == 0x0FA0 || type == 0x0FA8) && p + 8 + len <= s.size) {
                    all += if (type == 0x0FA0) String(s, p + 8, len, Charsets.UTF_16LE) else String(s, p + 8, len, cp1252); p += 8 + len
                } else p += if (u16(s, p) and 0xF == 0xF) 8 else 8 + len
            }
            if (all.isEmpty()) throw UnsupportedFile()
            return Rendered(listOf(Html.page(pal, "<div class=\"slide\">" + all.joinToString("") { "<p>" + Html.esc(it).replace("\r", "<br>") + "</p>" } + "</div>", "slides")), notice = R.string.legacy_note)
        }
        val pages = filled.map { texts ->
            val body = texts.mapIndexed { i, t ->
                val h = Html.esc(t).replace("\r", "<br>").replace("\u000B", "<br>")
                if (i == 0) "<h2>$h</h2>" else "<p>$h</p>"
            }.joinToString("")
            Html.page(pal, "<div class=\"slide\">$body</div>", "slides")
        }
        return Rendered(pages, mode = Rendered.Mode.PAGED, notice = R.string.legacy_note)
    }
}
