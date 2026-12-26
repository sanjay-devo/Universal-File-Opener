package com.fileopener.icc

import android.util.Base64
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * PowerPoint renderer that keeps the original layout: every shape, picture, table and text box is placed at
 * its real position and size (as % of the slide), with fills, outlines, backgrounds from slide / layout / master,
 * theme colours and fonts. Font sizes use container units (cqw) so a slide looks the same at any width.
 */
internal object Pptx {

    class N(val name: String, val attrs: Map<String, String>) {
        val kids = ArrayList<N>()
        var text = StringBuilder()
        operator fun get(a: String) = attrs[a]
        fun c(n: String): N? = kids.firstOrNull { it.name == n }
        fun all(n: String) = kids.filter { it.name == n }
        fun path(vararg ns: String): N? { var x: N? = this; for (n in ns) x = x?.c(n); return x }
        fun find(n: String): N? { for (k in kids) { if (k.name == n) return k; k.find(n)?.let { return it } }; return null }
    }

    fun dom(bytes: ByteArray?): N? {
        bytes ?: return null
        return runCatching {
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(ByteArrayInputStream(bytes), null)
            val stack = ArrayList<N>()
            var root: N? = null
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> {
                        val m = HashMap<String, String>(p.attributeCount * 2)
                        for (i in 0 until p.attributeCount) m[p.getAttributeName(i)] = p.getAttributeValue(i)
                        val n = N(p.name, m)
                        if (stack.isEmpty()) root = n else stack.last().kids += n
                        stack += n
                    }
                    XmlPullParser.TEXT -> if (stack.isNotEmpty()) stack.last().text.append(p.text)
                    XmlPullParser.END_TAG -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                }
            }
            root
        }.getOrNull()
    }

    private class Part(val path: String, val root: N?, val rels: Map<String, String>)

    private class Ctx(
        val zip: Map<String, ByteArray>, val cx: Double, val cy: Double,
        val theme: Map<String, String>, val majorFont: String, val minorFont: String,
        val clrMap: Map<String, String>, val master: Part?, val layout: Part?, val slide: Part,
        val imgCache: HashMap<String, String>
    )

    private class Box(val x: Double, val y: Double, val w: Double, val h: Double)

    fun render(zip: Map<String, ByteArray>, pal: Palette, rels: (String) -> Map<String, String>, resolveRel: (String, String) -> String): Rendered? {
        val pres = dom(zip["ppt/presentation.xml"]) ?: return null
        val prel = rels("ppt/_rels/presentation.xml.rels")
        val sz = pres.c("p:sldSz")
        val cx = sz?.get("cx")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 12192000.0
        val cy = sz?.get("cy")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 6858000.0
        val slidePaths = pres.c("p:sldIdLst")?.all("p:sldId")?.mapNotNull { s -> s["r:id"]?.let { prel[it] } }.orEmpty()
        if (slidePaths.isEmpty()) return null
        fun relsOf(path: String) = rels(path.substringBeforeLast('/') + "/_rels/" + path.substringAfterLast('/') + ".rels")
        val partCache = HashMap<String, Part>()
        fun part(path: String) = partCache.getOrPut(path) { Part(path, dom(zip[path]), relsOf(path)) }
        val imgCache = HashMap<String, String>()
        val bodies = ArrayList<String>()
        val notes = ArrayList<String>()
        for (path in slidePaths) {
            val slide = part(path)
            val layoutPath = slide.rels.values.firstOrNull { it.contains("slideLayout") }
            val layout = layoutPath?.let { part(it) }
            val masterPath = layout?.rels?.values?.firstOrNull { it.contains("slideMaster") }
            val master = masterPath?.let { part(it) }
            val themePath = master?.rels?.values?.firstOrNull { it.contains("theme/") }
            val (theme, fonts) = themeOf(themePath?.let { dom(zip[it]) })
            val clrMap = HashMap<String, String>()
            (master?.root?.c("p:clrMap"))?.attrs?.let { clrMap.putAll(it) }
            layout?.root?.path("p:clrMapOvr", "a:overrideClrMapping")?.attrs?.let { clrMap.putAll(it) }
            slide.root?.path("p:clrMapOvr", "a:overrideClrMapping")?.attrs?.let { clrMap.putAll(it) }
            val ctx = Ctx(zip, cx, cy, theme, fonts.first, fonts.second, clrMap, master, layout, slide, imgCache)
            notes += runCatching { slide.rels.values.firstOrNull { it.contains("notesSlide") }?.let { notesText(dom(zip[it])) } }.getOrNull() ?: ""
            bodies += runCatching { slideHtml(ctx) }.getOrElse { "<div class=\"pslide\" style=\"aspect-ratio:${cx}/${cy}\"></div>" }
        }
        val pages = bodies.map { Html.page(pal, it, "slides pdeck") }
        val deck = StringBuilder()
        bodies.forEachIndexed { i, b -> deck.append("<div class=\"pwrap\" id=\"s$i\">").append(b).append("<div class=\"pnum\">").append(i + 1).append("</div></div>") }
        return Rendered(pages, mode = Rendered.Mode.PAGED, notes = notes, deck = Html.page(pal, deck.toString(), "slides pdeck deckview") )
    }

    private fun notesText(root: N?): String {
        root ?: return ""
        val out = StringBuilder()
        fun walk(n: N) {
            if (n.name == "p:sp") {
                val ph = n.find("p:ph")
                if (ph != null && (ph["type"] ?: "body") == "body") n.find("p:txBody")?.all("a:p")?.forEach { p ->
                    val t = StringBuilder(); collectText(p, t); if (t.isNotBlank()) out.append(t.trim()).append('\n')
                }
                return
            }
            n.kids.forEach { walk(it) }
        }
        walk(root)
        return out.toString().trim()
    }

    private fun collectText(n: N, out: StringBuilder) {
        when (n.name) { "a:t" -> out.append(n.text); "a:br" -> out.append('\n'); else -> n.kids.forEach { collectText(it, out) } }
    }

    private fun themeOf(t: N?): Pair<Map<String, String>, Pair<String, String>> {
        val m = HashMap<String, String>()
        val scheme = t?.find("a:clrScheme")
        scheme?.kids?.forEach { k ->
            val v = k.c("a:srgbClr")?.get("val") ?: k.c("a:sysClr")?.let { it["lastClr"] ?: if (it["val"] == "window") "FFFFFF" else "000000" }
            if (v != null) m[k.name.removePrefix("a:")] = v
        }
        val fs = t?.find("a:fontScheme")
        val major = fs?.path("a:majorFont", "a:latin")?.get("typeface") ?: ""
        val minor = fs?.path("a:minorFont", "a:latin")?.get("typeface") ?: ""
        return m to (major to minor)
    }

    // ---------- colours ----------
    private fun hsl(r: Double, g: Double, b: Double): DoubleArray {
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val l = (mx + mn) / 2
        if (mx == mn) return doubleArrayOf(0.0, 0.0, l)
        val d = mx - mn
        val s = if (l > 0.5) d / (2 - mx - mn) else d / (mx + mn)
        val h = when (mx) { r -> (g - b) / d + (if (g < b) 6 else 0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 } / 6
        return doubleArrayOf(h, s, l)
    }

    private fun rgb(h: Double, s: Double, l: Double): DoubleArray {
        if (s == 0.0) return doubleArrayOf(l, l, l)
        fun f(p: Double, q: Double, t0: Double): Double { var t = t0; if (t < 0) t += 1.0; if (t > 1) t -= 1.0
            return when { t < 1.0 / 6 -> p + (q - p) * 6 * t; t < 0.5 -> q; t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6; else -> p } }
        val q = if (l < 0.5) l * (1 + s) else l + s - l * s; val p = 2 * l - q
        return doubleArrayOf(f(p, q, h + 1.0 / 3), f(p, q, h), f(p, q, h - 1.0 / 3))
    }

    /** Resolves a colour element (a:srgbClr, a:schemeClr, ...) with lumMod/lumOff/tint/shade/alpha to CSS. */
    private fun color(ctx: Ctx, el: N?, phClr: String? = null): String? {
        el ?: return null
        var hex: String? = when (el.name) {
            "a:srgbClr" -> el["val"]
            "a:sysClr" -> el["lastClr"] ?: if (el["val"] == "window") "FFFFFF" else "000000"
            "a:prstClr" -> when (el["val"]) { "white" -> "FFFFFF"; "black" -> "000000"; "red" -> "FF0000"; "green" -> "00FF00"; "blue" -> "0000FF"; "yellow" -> "FFFF00"; "gray", "grey" -> "808080"; else -> "000000" }
            "a:scrgbClr" -> {
                fun pc(a: String) = ((el[a]?.toDoubleOrNull() ?: 0.0) / 100000 * 255).toInt().coerceIn(0, 255)
                String.format("%02X%02X%02X", pc("r"), pc("g"), pc("b"))
            }
            "a:schemeClr" -> {
                val v = el["val"] ?: ""
                if (v == "phClr") phClr?.removePrefix("#")?.take(6) else {
                    val mapped = ctx.clrMap[v] ?: when (v) { "tx1" -> "dk1"; "bg1" -> "lt1"; "tx2" -> "dk2"; "bg2" -> "lt2"; else -> v }
                    ctx.theme[mapped] ?: ctx.theme[v]
                }
            }
            else -> null
        }
        hex ?: return null
        if (hex.length < 6) return null
        var r = hex.substring(0, 2).toInt(16) / 255.0; var g = hex.substring(2, 4).toInt(16) / 255.0; var b = hex.substring(4, 6).toInt(16) / 255.0
        var alpha = 1.0
        for (m in el.kids) {
            val v = (m["val"]?.toDoubleOrNull() ?: continue) / 100000
            when (m.name) {
                "a:lumMod" -> { val x = hsl(r, g, b); x[2] = (x[2] * v).coerceIn(0.0, 1.0); val y = rgb(x[0], x[1], x[2]); r = y[0]; g = y[1]; b = y[2] }
                "a:lumOff" -> { val x = hsl(r, g, b); x[2] = (x[2] + v).coerceIn(0.0, 1.0); val y = rgb(x[0], x[1], x[2]); r = y[0]; g = y[1]; b = y[2] }
                "a:tint" -> { r += (1 - r) * (1 - v); g += (1 - g) * (1 - v); b += (1 - b) * (1 - v) }
                "a:shade" -> { r *= v; g *= v; b *= v }
                "a:alpha" -> alpha = v
            }
        }
        fun c(x: Double) = (x.coerceIn(0.0, 1.0) * 255).toInt()
        hex = String.format("#%02X%02X%02X", c(r), c(g), c(b))
        return if (alpha < 0.999) String.format(Locale.US, "rgba(%d,%d,%d,%.3f)", c(r), c(g), c(b), alpha) else hex
    }

    private fun colorChild(ctx: Ctx, parent: N?, phClr: String? = null): String? =
        parent?.kids?.firstOrNull { it.name.endsWith("Clr") }?.let { color(ctx, it, phClr) }

    private fun img(ctx: Ctx, part: Part, rid: String?): String? {
        val path = rid?.let { part.rels[it] } ?: return null
        ctx.imgCache[path]?.let { return it }
        val b = ctx.zip[path] ?: return null
        val mime = when (Kind.ext(path)) { "png" -> "image/png"; "gif" -> "image/gif"; "bmp" -> "image/bmp"; "webp" -> "image/webp"; "svg" -> "image/svg+xml"; "jpg", "jpeg" -> "image/jpeg"; else -> return null }
        val uri = "data:$mime;base64," + Base64.encodeToString(b, Base64.NO_WRAP)
        ctx.imgCache[path] = uri
        return uri
    }

    /** CSS background for a fill element holder (spPr / bgPr / tcPr). null = no fill info, "" = explicit none. */
    private fun fill(ctx: Ctx, part: Part, holder: N?, phClr: String? = null): String? {
        holder ?: return null
        holder.c("a:noFill")?.let { return "" }
        holder.c("a:solidFill")?.let { return colorChild(ctx, it, phClr)?.let { c -> "background:$c;" } ?: "" }
        holder.c("a:gradFill")?.let { g ->
            val stops = g.c("a:gsLst")?.all("a:gs")?.mapNotNull { gs ->
                val c = colorChild(ctx, gs, phClr) ?: return@mapNotNull null
                val pos = (gs["pos"]?.toDoubleOrNull() ?: 0.0) / 1000
                pos to c
            }?.sortedBy { it.first }.orEmpty()
            if (stops.isEmpty()) return ""
            if (stops.size == 1) return "background:${stops[0].second};"
            val s = stops.joinToString(",") { "${it.second} ${String.format(Locale.US, "%.1f", it.first)}%" }
            return if (g.c("a:path") != null) "background:radial-gradient(circle,$s);"
            else {
                val ang = (g.c("a:lin")?.get("ang")?.toDoubleOrNull() ?: 0.0) / 60000
                "background:linear-gradient(${String.format(Locale.US, "%.1f", ang + 90)}deg,$s);"
            }
        }
        holder.c("a:blipFill")?.let { bf ->
            val u = img(ctx, part, bf.c("a:blip")?.get("r:embed")) ?: return ""
            val tile = bf.c("a:tile") != null
            return "background:url('$u') center/${if (tile) "auto" else "100% 100%"} ${if (tile) "repeat" else "no-repeat"};"
        }
        holder.c("a:pattFill")?.let { return colorChild(ctx, it.c("a:bgClr"))?.let { c -> "background:$c;" } ?: "" }
        holder.c("a:grpFill")?.let { return "" }
        return null
    }

    // ---------- background ----------
    private fun background(ctx: Ctx): String {
        for (pt in listOf(ctx.slide, ctx.layout, ctx.master)) {
            val bg = pt?.root?.path("p:cSld", "p:bg") ?: continue
            bg.c("p:bgPr")?.let { pr -> fill(ctx, pt, pr)?.let { return it.ifEmpty { "background:#fff;" } } }
            bg.c("p:bgRef")?.let { ref ->
                val c = colorChild(ctx, ref) ?: "#FFFFFF"
                val idx = ref["idx"]?.toIntOrNull() ?: 0
                // idx 1001+ = theme background fill list; use the colour (gradients/images from the theme are approximated)
                return if (idx in 1..999 || idx >= 1001) "background:$c;" else "background:$c;"
            }
        }
        val lt = ctx.theme[ctx.clrMap["bg1"] ?: "lt1"] ?: "FFFFFF"
        return "background:#$lt;"
    }

    // ---------- placeholders ----------
    private fun phOf(sp: N): N? = sp.path("p:nvSpPr", "p:nvPr", "p:ph") ?: sp.path("p:nvPicPr", "p:nvPr", "p:ph") ?: sp.path("p:nvGraphicFramePr", "p:nvPr", "p:ph")

    private fun normType(t: String?) = when (t) { null, "", "obj" -> "body"; "ctrTitle" -> "title"; "subTitle" -> "body"; else -> t }

    /** The layout / master shape this placeholder inherits from. */
    private fun phMatch(part: Part?, ph: N): N? {
        val tree = part?.root?.path("p:cSld", "p:spTree") ?: return null
        val idx = ph["idx"]; val type = ph["type"]
        var byType: N? = null; var byNorm: N? = null
        fun walk(n: N): N? {
            for (k in n.kids) {
                if (k.name == "p:grpSp") { walk(k)?.let { return it }; continue }
                val p = phOf(k) ?: continue
                if (idx != null && p["idx"] == idx && (type == null || p["type"] == type || normType(p["type"]) == normType(type))) return k
                if (type != null && p["type"] == type && byType == null) byType = k
                if (byNorm == null && normType(p["type"]) == normType(type)) byNorm = k
            }
            return null
        }
        walk(tree)?.let { return it }
        if (idx != null) { // idx match alone
            fun w2(n: N): N? { for (k in n.kids) { if (k.name == "p:grpSp") { w2(k)?.let { return it }; continue }; if (phOf(k)?.get("idx") == idx) return k }; return null }
            w2(tree)?.let { return it }
        }
        return byType ?: byNorm
    }

    private fun xfrmOf(sp: N): N? = sp.path("p:spPr", "a:xfrm") ?: sp.c("p:xfrm") ?: sp.path("p:grpSpPr", "a:xfrm")

    private class Inherit(val layoutSp: N?, val masterSp: N?)

    // ---------- slide ----------
    private class Tf(val ox: Double, val oy: Double, val sx: Double, val sy: Double, val chx: Double, val chy: Double) {
        fun x(v: Double) = ox + (v - chx) * sx
        fun y(v: Double) = oy + (v - chy) * sy
    }

    private fun slideHtml(ctx: Ctx): String {
        val out = StringBuilder()
        val idTf = Tf(0.0, 0.0, 1.0, 1.0, 0.0, 0.0)
        val showMaster = ctx.slide.root?.get("showMasterSp") != "0" && ctx.layout?.root?.get("showMasterSp") != "0"
        if (showMaster) ctx.master?.let { m -> m.root?.path("p:cSld", "p:spTree")?.let { tree(ctx, m, it, idTf, out, decorOnly = true) } }
        if (ctx.slide.root?.get("showMasterSp") != "0") ctx.layout?.let { l -> l.root?.path("p:cSld", "p:spTree")?.let { tree(ctx, l, it, idTf, out, decorOnly = true) } }
        ctx.slide.root?.path("p:cSld", "p:spTree")?.let { tree(ctx, ctx.slide, it, idTf, out, decorOnly = false) }
        val ar = String.format(Locale.US, "%.0f/%.0f", ctx.cx / 1000, ctx.cy / 1000)
        val r = String.format(Locale.US, "%.4f", ctx.cx / ctx.cy)
        return "<div class=\"pslide\" style=\"aspect-ratio:$ar;--r:$r;${background(ctx)}\">$out</div>"
    }

    private fun pct(v: Double, total: Double) = String.format(Locale.US, "%.3f%%", v / total * 100)
    private fun cqw(ctx: Ctx, emu: Double) = String.format(Locale.US, "%.3fcqw", emu / ctx.cx * 100)

    private fun tree(ctx: Ctx, part: Part, tree: N, tf: Tf, out: StringBuilder, decorOnly: Boolean) {
        for (k in tree.kids) {
            val isPh = phOf(k) != null
            if (decorOnly && isPh) continue
            runCatching {
                when (k.name) {
                    "p:sp", "p:cxnSp" -> shape(ctx, part, k, tf, out)
                    "p:pic" -> pic(ctx, part, k, tf, out)
                    "p:graphicFrame" -> frame(ctx, part, k, tf, out)
                    "p:grpSp" -> group(ctx, part, k, tf, out, decorOnly)
                    "mc:AlternateContent" -> {
                        val alt = k.c("mc:Fallback") ?: k.c("mc:Choice")
                        alt?.let { tree(ctx, part, it, tf, out, decorOnly) }
                    }
                }
            }
        }
    }

    private fun group(ctx: Ctx, part: Part, g: N, tf: Tf, out: StringBuilder, decorOnly: Boolean) {
        val x = g.path("p:grpSpPr", "a:xfrm") ?: run { tree(ctx, part, g, tf, out, decorOnly); return }
        fun d(n: N?, a: String) = n?.get(a)?.toDoubleOrNull() ?: 0.0
        val off = x.c("a:off"); val ext = x.c("a:ext"); val chOff = x.c("a:chOff"); val chExt = x.c("a:chExt")
        val ew = d(ext, "cx"); val eh = d(ext, "cy"); val cw = d(chExt, "cx"); val ch = d(chExt, "cy")
        val sx = if (cw > 0) ew / cw else 1.0; val sy = if (ch > 0) eh / ch else 1.0
        val ox = tf.x(d(off, "x")); val oy = tf.y(d(off, "y"))
        tree(ctx, part, g, Tf(ox, oy, sx * tf.sx, sy * tf.sy, d(chOff, "x"), d(chOff, "y")), out, decorOnly)
    }

    private fun boxOf(ctx: Ctx, x: N?, tf: Tf): Box? {
        x ?: return null
        val off = x.c("a:off") ?: return null; val ext = x.c("a:ext") ?: return null
        val ox = off["x"]?.toDoubleOrNull() ?: 0.0; val oy = off["y"]?.toDoubleOrNull() ?: 0.0
        val w = ext["cx"]?.toDoubleOrNull() ?: 0.0; val h = ext["cy"]?.toDoubleOrNull() ?: 0.0
        return Box(tf.x(ox), tf.y(oy), w * tf.sx, h * tf.sy)
    }

    private fun posCss(ctx: Ctx, b: Box, x: N?): String = buildString {
        append("left:").append(pct(b.x, ctx.cx)).append(";top:").append(pct(b.y, ctx.cy))
        append(";width:").append(pct(b.w, ctx.cx)).append(";height:").append(pct(b.h, ctx.cy)).append(';')
        val rot = (x?.get("rot")?.toDoubleOrNull() ?: 0.0) / 60000
        val fh = x?.get("flipH") == "1"; val fv = x?.get("flipV") == "1"
        if (rot != 0.0 || fh || fv) {
            append("transform:")
            if (rot != 0.0) append(String.format(Locale.US, "rotate(%.2fdeg) ", rot))
            if (fh) append("scaleX(-1) "); if (fv) append("scaleY(-1)")
            append(';')
        }
    }

    private fun lineCss(ctx: Ctx, part: Part, ln: N?, styleLn: String?): String {
        if (ln == null) return styleLn?.let { "border:${String.format(Locale.US, "%.3f", 9525.0 / ctx.cx * 100)}cqw solid $it;" } ?: ""
        if (ln.c("a:noFill") != null) return ""
        val c = ln.c("a:solidFill")?.let { colorChild(ctx, it) } ?: styleLn ?: return ""
        val w = ln["w"]?.toDoubleOrNull() ?: 9525.0
        val dash = ln.c("a:prstDash")?.get("val")?.let { if (it.contains("dot")) "dotted" else if (it != "solid") "dashed" else "solid" } ?: "solid"
        return "border:${String.format(Locale.US, "%.3f", maxOf(w, 6350.0) / ctx.cx * 100)}cqw $dash $c;"
    }

    private fun shape(ctx: Ctx, part: Part, sp: N, tf: Tf, out: StringBuilder) {
        val ph = phOf(sp)
        val inh = if (ph != null && part === ctx.slide) {
            val l = phMatch(ctx.layout, ph); val m = phMatch(ctx.master, l?.let { phOf(it) } ?: ph)
            Inherit(l, m)
        } else if (ph != null && part === ctx.layout) Inherit(null, phMatch(ctx.master, ph)) else Inherit(null, null)
        val x = xfrmOf(sp)?.takeIf { it.c("a:off") != null } ?: inh.layoutSp?.let { xfrmOf(it) }?.takeIf { it.c("a:off") != null }
            ?: inh.masterSp?.let { xfrmOf(it) }
        val box = boxOf(ctx, x, if (xfrmOf(sp)?.c("a:off") != null) tf else Tf(0.0, 0.0, 1.0, 1.0, 0.0, 0.0)) ?: return
        val spPr = sp.c("p:spPr")
        val style = sp.c("p:style")
        val styleFill = style?.c("a:fillRef")?.let { r -> if ((r["idx"] ?: "0") == "0") null else colorChild(ctx, r) }
        val styleLn = style?.c("a:lnRef")?.let { r -> if ((r["idx"] ?: "0") == "0") null else colorChild(ctx, r) }
        val f = fill(ctx, part, spPr, styleFill) ?: inh.layoutSp?.let { fill(ctx, ctx.layout!!, it.c("p:spPr")) }
            ?: inh.masterSp?.let { fill(ctx, ctx.master!!, it.c("p:spPr")) } ?: styleFill?.let { "background:$it;" } ?: ""
        val geom = spPr?.c("a:prstGeom")?.get("prst") ?: "rect"
        val isLine = sp.name == "p:cxnSp" || geom.contains("line", true) || geom.contains("Connector")
        val css = StringBuilder(posCss(ctx, box, x))
        if (isLine) {
            val ln = spPr?.c("a:ln")
            val c = ln?.c("a:solidFill")?.let { colorChild(ctx, it) } ?: styleLn ?: "#000"
            if (ln?.c("a:noFill") != null) return
            val w = maxOf(ln?.get("w")?.toDoubleOrNull() ?: 12700.0, 6350.0)
            val fh = x?.get("flipH") == "1"; val fv = x?.get("flipV") == "1"
            val (x1, x2) = if (fh) 100 to 0 else 0 to 100; val (y1, y2) = if (fv) 100 to 0 else 0 to 100
            val sw = String.format(Locale.US, "%.3f", w / ctx.cx * 100)
            val pos = "left:${pct(box.x, ctx.cx)};top:${pct(box.y, ctx.cy)};width:${pct(maxOf(box.w, 1.0), ctx.cx)};height:${pct(maxOf(box.h, 1.0), ctx.cy)};"
            out.append("<svg class=\"psp\" style=\"$pos overflow:visible\" viewBox=\"0 0 100 100\" preserveAspectRatio=\"none\"><line x1=\"$x1\" y1=\"$y1\" x2=\"$x2\" y2=\"$y2\" stroke=\"$c\" style=\"stroke-width:${sw}cqw\" vector-effect=\"non-scaling-stroke\"/></svg>")
            return
        }
        css.append(f)
        css.append(lineCss(ctx, part, spPr?.c("a:ln"), if (ph == null) styleLn else null))
        when {
            geom == "ellipse" || geom == "flowChartConnector" -> css.append("border-radius:50%;")
            geom.startsWith("round") || geom == "flowChartAlternateProcess" -> {
                val adj = spPr?.path("a:prstGeom", "a:avLst")?.kids?.firstOrNull()?.get("fmla")?.removePrefix("val ")?.toDoubleOrNull() ?: 16667.0
                css.append("border-radius:").append(cqw(ctx, minOf(box.w, box.h) * adj / 100000)).append(';')
            }
            geom == "triangle" -> css.append("clip-path:polygon(50% 0,100% 100%,0 100%);")
            geom == "rtTriangle" -> css.append("clip-path:polygon(0 0,100% 100%,0 100%);")
            geom == "diamond" -> css.append("clip-path:polygon(50% 0,100% 50%,50% 100%,0 50%);")
            geom == "parallelogram" -> css.append("clip-path:polygon(25% 0,100% 0,75% 100%,0 100%);")
            geom == "trapezoid" -> css.append("clip-path:polygon(25% 0,75% 0,100% 100%,0 100%);")
            geom == "pentagon" || geom == "homePlate" -> css.append("clip-path:polygon(0 0,80% 0,100% 50%,80% 100%,0 100%);")
            geom == "chevron" -> css.append("clip-path:polygon(0 0,75% 0,100% 50%,75% 100%,0 100%,25% 50%);")
            geom == "hexagon" -> css.append("clip-path:polygon(25% 0,75% 0,100% 50%,75% 100%,25% 100%,0 50%);")
            geom == "rightArrow" -> css.append("clip-path:polygon(0 25%,60% 25%,60% 0,100% 50%,60% 100%,60% 75%,0 75%);")
            geom == "leftArrow" -> css.append("clip-path:polygon(100% 25%,40% 25%,40% 0,0 50%,40% 100%,40% 75%,100% 75%);")
            geom == "star5" -> css.append("clip-path:polygon(50% 0,61% 35%,98% 35%,68% 57%,79% 91%,50% 70%,21% 91%,32% 57%,2% 35%,39% 35%);")
        }
        // shape blip fill as picture
        val txBody = sp.c("p:txBody")
        val text = txBody?.let { textHtml(ctx, part, sp, it, ph, inh, style) } ?: ""
        val bodyPr = txBody?.c("a:bodyPr")
        val bp = bodyPr ?: inh.layoutSp?.path("p:txBody", "a:bodyPr") ?: inh.masterSp?.path("p:txBody", "a:bodyPr")
        fun ins(a: String, d: Double) = (bodyPr?.get(a) ?: inh.layoutSp?.path("p:txBody", "a:bodyPr")?.get(a) ?: inh.masterSp?.path("p:txBody", "a:bodyPr")?.get(a))?.toDoubleOrNull() ?: d
        val anchor = bodyPr?.get("anchor") ?: inh.layoutSp?.path("p:txBody", "a:bodyPr")?.get("anchor") ?: inh.masterSp?.path("p:txBody", "a:bodyPr")?.get("anchor")
            ?: if (ph != null && normType(ph["type"]) == "title" && ph["type"] != "ctrTitle") "ctr" else if (ph?.get("type") == "ctrTitle") "b" else "t"
        val just = when (anchor) { "ctr" -> "center"; "b" -> "flex-end"; else -> "flex-start" }
        css.append("display:flex;flex-direction:column;justify-content:").append(just).append(';')
        css.append("padding:").append(cqw(ctx, ins("tIns", 45720.0))).append(' ').append(cqw(ctx, ins("rIns", 91440.0))).append(' ')
            .append(cqw(ctx, ins("bIns", 45720.0))).append(' ').append(cqw(ctx, ins("lIns", 91440.0))).append(';')
        if (bp?.get("wrap") == "none") css.append("white-space:nowrap;")
        val vert = bp?.get("vert")
        if (vert == "vert" || vert == "eaVert") css.append("writing-mode:vertical-rl;")
        if (vert == "vert270") css.append("writing-mode:vertical-rl;transform:rotate(180deg);")
        if (text.isEmpty() && f.isEmpty() && !css.contains("border:")) return
        out.append("<div class=\"psp\" style=\"").append(css).append("\">").append(text).append("</div>")
    }

    private fun pic(ctx: Ctx, part: Part, p: N, tf: Tf, out: StringBuilder) {
        val x = p.path("p:spPr", "a:xfrm")
        val box = boxOf(ctx, x, tf) ?: run {
            val ph = phOf(p) ?: return
            val l = phMatch(ctx.layout, ph); boxOf(ctx, l?.let { xfrmOf(it) }, Tf(0.0, 0.0, 1.0, 1.0, 0.0, 0.0)) ?: return
        }
        val bf = p.c("p:blipFill") ?: return
        val u = img(ctx, part, bf.c("a:blip")?.get("r:embed")) ?: return
        val css = StringBuilder(posCss(ctx, box, x))
        val geom = p.path("p:spPr", "a:prstGeom")?.get("prst")
        if (geom == "ellipse") css.append("border-radius:50%;")
        if (geom?.startsWith("round") == true) css.append("border-radius:").append(cqw(ctx, minOf(box.w, box.h) * 0.16667)).append(';')
        css.append(lineCss(ctx, part, p.path("p:spPr", "a:ln"), null))
        val src = bf.c("a:srcRect")
        if (src != null && src.attrs.isNotEmpty()) {
            fun v(a: String) = (src[a]?.toDoubleOrNull() ?: 0.0) / 100000
            val l = v("l"); val t = v("t"); val r = v("r"); val b = v("b")
            val sw = 1 - l - r; val sh = 1 - t - b
            if (sw > 0.01 && sh > 0.01) {
                css.append("overflow:hidden;")
                val iw = 100 / sw; val ih = 100 / sh
                out.append("<div class=\"psp\" style=\"").append(css).append("\"><img src=\"").append(u).append("\" style=\"position:absolute;max-width:none;border-radius:0;")
                    .append(String.format(Locale.US, "width:%.3f%%;height:%.3f%%;left:%.3f%%;top:%.3f%%", iw, ih, -l * iw, -t * ih)).append("\"></div>")
                return
            }
        }
        out.append("<img class=\"psp\" src=\"").append(u).append("\" style=\"").append(css).append("\">")
    }

    private fun frame(ctx: Ctx, part: Part, g: N, tf: Tf, out: StringBuilder) {
        val box = boxOf(ctx, g.c("p:xfrm"), tf) ?: return
        val gd = g.path("a:graphic", "a:graphicData") ?: return
        val tbl = gd.c("a:tbl")
        val css = posCss(ctx, box, null)
        if (tbl == null) {
            // charts/diagrams: show the fallback picture if any
            val alt = g.find("p:pic") ?: g.find("a:blip")?.let { null }
            if (alt != null) pic(ctx, part, alt, tf, out)
            return
        }
        val cols = tbl.c("a:tblGrid")?.all("a:gridCol")?.map { it["w"]?.toDoubleOrNull() ?: 0.0 }.orEmpty()
        val tw = cols.sum().takeIf { it > 0 } ?: box.w
        val sb = StringBuilder("<div class=\"psp ptbl\" style=\"$css height:auto\"><table style=\"width:100%;height:100%;table-layout:fixed\"><colgroup>")
        cols.forEach { sb.append("<col style=\"width:").append(String.format(Locale.US, "%.3f%%", it / tw * 100)).append("\">") }
        sb.append("</colgroup>")
        val tblPr = tbl.c("a:tblPr")
        val first = tblPr?.get("firstRow") == "1"; val band = tblPr?.get("bandRow") == "1"
        val accent = "#" + (ctx.theme["accent1"] ?: "4472C4")
        tbl.all("a:tr").forEachIndexed { ri, tr ->
            val h = tr["h"]?.toDoubleOrNull() ?: 0.0
            sb.append("<tr style=\"height:").append(pct(h, box.h.takeIf { it > 0 } ?: h)).append("\">")
            tr.all("a:tc").forEach { tc ->
                if (tc["hMerge"] == "1" || tc["vMerge"] == "1") return@forEach
                val tcPr = tc.c("a:tcPr")
                var cf = fill(ctx, part, tcPr)
                if (cf == null) cf = when { first && ri == 0 -> "background:$accent;color:#fff;"; band && ri % 2 == 1 -> "background:#CFD5EA;"; band -> "background:#E9EBF5;"; else -> "" }
                val bord = StringBuilder()
                for ((tag, side) in listOf("a:lnL" to "left", "a:lnR" to "right", "a:lnT" to "top", "a:lnB" to "bottom")) {
                    val ln = tcPr?.c(tag) ?: continue
                    if (ln.c("a:noFill") != null) continue
                    val c = ln.c("a:solidFill")?.let { colorChild(ctx, it) } ?: continue
                    val w = maxOf(ln["w"]?.toDoubleOrNull() ?: 12700.0, 6350.0)
                    bord.append("border-$side:${String.format(Locale.US, "%.3f", w / ctx.cx * 100)}cqw solid $c;")
                }
                if (bord.isEmpty()) bord.append("border:0.08cqw solid #fff;")
                val anchor = when (tcPr?.get("anchor")) { "ctr" -> "middle"; "b" -> "bottom"; else -> "top" }
                sb.append("<td")
                tc["gridSpan"]?.let { sb.append(" colspan=\"").append(it).append('"') }
                tc["rowSpan"]?.let { sb.append(" rowspan=\"").append(it).append('"') }
                sb.append(" style=\"").append(cf).append(bord).append("vertical-align:").append(anchor).append(";padding:")
                    .append(cqw(ctx, 45720.0)).append(' ').append(cqw(ctx, 91440.0)).append("\">")
                tc.c("a:txBody")?.let { sb.append(textHtml(ctx, part, tc, it, null, Inherit(null, null), null, defaultSize = 1800, headerWhite = first && ri == 0 && tcPr?.c("a:solidFill") == null)) }
                sb.append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table></div>")
        out.append(sb)
    }

    // ---------- text ----------
    private fun lvlPr(list: N?, lvl: Int): N? = list?.c("a:lvl${lvl + 1}pPr")

    private fun textHtml(ctx: Ctx, part: Part, sp: N, body: N, ph: N?, inh: Inherit, style: N?, defaultSize: Int = 1800, headerWhite: Boolean = false): String {
        val type = ph?.let { normType(it["type"]) }
        val masterStyles = ctx.master?.root?.c("p:txStyles")
        val masterList = when { ph == null -> masterStyles?.c("p:otherStyle"); type == "title" -> masterStyles?.c("p:titleStyle"); type == "body" -> masterStyles?.c("p:bodyStyle"); else -> masterStyles?.c("p:otherStyle") }
        val lists = listOfNotNull(body.c("a:lstStyle"), inh.layoutSp?.path("p:txBody", "a:lstStyle"), inh.masterSp?.path("p:txBody", "a:lstStyle"), masterList)
        val scale = (body.path("a:bodyPr", "a:normAutofit")?.get("fontScale")?.toDoubleOrNull() ?: 100000.0) / 100000
        val spacingRed = (body.path("a:bodyPr", "a:normAutofit")?.get("lnSpcReduction")?.toDoubleOrNull() ?: 0.0) / 100000
        val styleFont = style?.c("a:fontRef")?.let { colorChild(ctx, it) }
        val out = StringBuilder()
        val autoNum = HashMap<Int, Int>()
        for (p in body.all("a:p")) {
            val pPr = p.c("a:pPr")
            val lvl = pPr?.get("lvl")?.toIntOrNull() ?: 0
            val chain = listOfNotNull(pPr) + lists.mapNotNull { lvlPr(it, lvl) }
            fun pa(a: String) = chain.firstNotNullOfOrNull { it[a] }
            fun pc(n: String) = chain.firstNotNullOfOrNull { it.c(n) }
            val defs = chain.mapNotNull { it.c("a:defRPr") }
            val algn = when (pa("algn")) { "ctr" -> "center"; "r" -> "right"; "just", "dist" -> "justify"; else -> "left" }
            val marL = pa("marL")?.toDoubleOrNull() ?: 0.0
            val indent = pa("indent")?.toDoubleOrNull() ?: 0.0
            // bullet
            val bulletEl = chain.firstOrNull { it.c("a:buNone") != null || it.c("a:buChar") != null || it.c("a:buAutoNum") != null || it.c("a:buBlip") != null }
            val runs = p.kids.filter { it.name == "a:r" || it.name == "a:br" || it.name == "a:fld" }
            val hasText = runs.any { r -> (r.c("a:t")?.text?.isNotEmpty() == true) }
            // run defaults
            fun defAttr(a: String) = defs.firstNotNullOfOrNull { it[a] }
            fun defChild(n: String) = defs.firstNotNullOfOrNull { it.c(n) }
            val firstRun = runs.firstOrNull { it.name == "a:r" }?.c("a:rPr")
            val szFirst = (firstRun?.get("sz") ?: defAttr("sz"))?.toDoubleOrNull() ?: defaultSize.toDouble()
            val colFirst = firstRun?.c("a:solidFill")?.let { colorChild(ctx, it) } ?: defChild("a:solidFill")?.let { colorChild(ctx, it) } ?: styleFont
            var bullet = ""
            if (hasText && bulletEl != null && bulletEl.c("a:buNone") == null) {
                val bc = pc("a:buClr")?.let { colorChild(ctx, it) } ?: colFirst
                val bsz = pc("a:buSzPct")?.get("val")?.toDoubleOrNull()?.let { it / 100000 } ?: 1.0
                val font = pc("a:buFont")?.get("typeface")
                val ch = bulletEl.c("a:buChar")?.get("char")?.let { c -> when {
                    font?.contains("Wingdings") == true -> when (c) { "§" -> "■"; "Ø" -> "➢"; "ü" -> "✓"; "q" -> "❑"; "v" -> "❖"; "l" -> "●"; "n" -> "■"; else -> "•" }
                    font == "Symbol" && c == "·" -> "•"
                    else -> c } }
                val num = bulletEl.c("a:buAutoNum")?.let { an ->
                    val start = an["startAt"]?.toIntOrNull() ?: 1
                    val n = (autoNum[lvl] ?: (start - 1)) + 1; autoNum[lvl] = n
                    val t = an["type"] ?: "arabicPeriod"
                    val s = when { t.startsWith("alphaLc") -> ('a' + (n - 1) % 26).toString(); t.startsWith("alphaUc") -> ('A' + (n - 1) % 26).toString()
                        t.startsWith("romanLc") -> roman(n).lowercase(); t.startsWith("romanUc") -> roman(n); else -> n.toString() }
                    when { t.endsWith("ParenBoth") -> "($s)"; t.endsWith("ParenR") -> "$s)"; t.endsWith("Plain") -> s; else -> "$s." }
                }
                val sym = num ?: ch ?: "•"
                val w = if (indent < 0) -indent else 0.0
                bullet = "<span style=\"display:inline-block;" + (if (w > 0) "width:${cqw(ctx, w)};margin-left:-${cqw(ctx, w)};" else "margin-right:0.6em;") +
                    (bc?.let { "color:$it;" } ?: "") + "font-size:${String.format(Locale.US, "%.0f", bsz * 100)}%\">" + Html.esc(sym) + "</span>"
            } else if (!hasText) autoNum.remove(lvl)
            val lnSpc = pc("a:lnSpc")?.c("a:spcPct")?.get("val")?.toDoubleOrNull()?.let { it / 100000 } ?: 1.0
            val spcBef = pc("a:spcBef")?.c("a:spcPts")?.get("val")?.toDoubleOrNull() ?: 0.0
            val spcAft = pc("a:spcAft")?.c("a:spcPts")?.get("val")?.toDoubleOrNull() ?: 0.0
            val lh = String.format(Locale.US, "%.2f", maxOf(0.8, (lnSpc - spacingRed) * 1.18))
            val pcss = StringBuilder("text-align:$algn;line-height:$lh;")
            if (marL > 0 || indent != 0.0) pcss.append("padding-left:").append(cqw(ctx, marL)).append(';')
            if (bullet.isEmpty() && indent > 0) pcss.append("text-indent:").append(cqw(ctx, indent)).append(';')
            if (spcBef > 0) pcss.append("margin-top:").append(cqw(ctx, spcBef / 100 * 12700 * scale)).append(';')
            if (spcAft > 0) pcss.append("margin-bottom:").append(cqw(ctx, spcAft / 100 * 12700 * scale)).append(';')
            pcss.append("font-size:").append(cqw(ctx, szFirst / 100 * 12700 * scale)).append(';')
            val sb = StringBuilder()
            for (r in runs) {
                if (r.name == "a:br") { sb.append("<br>"); continue }
                val t = r.c("a:t")?.text?.toString() ?: ""
                if (t.isEmpty()) continue
                val rPr = r.c("a:rPr")
                fun ra(a: String) = rPr?.get(a) ?: defAttr(a)
                val szv = ra("sz")?.toDoubleOrNull() ?: defaultSize.toDouble()
                val col = rPr?.c("a:solidFill")?.let { colorChild(ctx, it) } ?: defChild("a:solidFill")?.let { colorChild(ctx, it) }
                    ?: (if (headerWhite) "#fff" else styleFont)
                val grad = rPr?.c("a:gradFill")?.let { g -> g.c("a:gsLst")?.kids?.firstOrNull()?.let { colorChild(ctx, it) } }
                val latin = rPr?.c("a:latin")?.get("typeface") ?: defChild("a:latin")?.get("typeface")
                val face = when { latin == null -> if (type == "title") ctx.majorFont else ctx.minorFont; latin == "+mj-lt" -> ctx.majorFont; latin == "+mn-lt" -> ctx.minorFont; else -> latin }
                val rc = StringBuilder()
                if (szv != szFirst) rc.append("font-size:").append(cqw(ctx, szv / 100 * 12700 * scale)).append(';')
                (col ?: grad)?.let { rc.append("color:").append(it).append(';') }
                if (ra("b") == "1") rc.append("font-weight:bold;")
                if (ra("i") == "1") rc.append("font-style:italic;")
                val u = ra("u"); val st = ra("strike")
                val deco = listOfNotNull(if (u != null && u != "none") "underline" else null, if (st != null && st != "noStrike") "line-through" else null)
                if (deco.isNotEmpty()) rc.append("text-decoration:").append(deco.joinToString(" ")).append(';')
                ra("baseline")?.toIntOrNull()?.let { if (it > 0) rc.append("vertical-align:super;font-size:70%;") else if (it < 0) rc.append("vertical-align:sub;font-size:70%;") }
                when (ra("cap")) { "all" -> rc.append("text-transform:uppercase;"); "small" -> rc.append("font-variant:small-caps;") }
                ra("spc")?.toDoubleOrNull()?.let { if (it != 0.0) rc.append("letter-spacing:").append(cqw(ctx, it / 100 * 12700 * scale)).append(';') }
                if (face.isNotEmpty()) rc.append("font-family:'").append(face.replace("'", "")).append("',sans-serif;")
                rPr?.c("a:highlight")?.let { h -> colorChild(ctx, h)?.let { rc.append("background:").append(it).append(';') } }
                sb.append("<span style=\"").append(rc).append("\">").append(Html.esc(t).replace("\t", "&emsp;")).append("</span>")
            }
            if (sb.isEmpty()) {
                // empty paragraph keeps its line height
                val es = (p.c("a:endParaRPr")?.get("sz") ?: defAttr("sz"))?.toDoubleOrNull() ?: szFirst
                out.append("<div style=\"font-size:").append(cqw(ctx, es / 100 * 12700 * scale)).append(";line-height:$lh\">&#8203;</div>")
                continue
            }
            if (colFirst != null) pcss.append("color:").append(colFirst).append(';') else if (headerWhite) pcss.append("color:#fff;")
            out.append("<div class=\"pp\" style=\"").append(pcss).append("\">").append(bullet).append(sb).append("</div>")
        }
        return out.toString()
    }

    private fun roman(n0: Int): String {
        var n = n0; val sb = StringBuilder()
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        for (i in v.indices) while (n >= v[i]) { sb.append(s[i]); n -= v[i] }
        return sb.toString()
    }
}
