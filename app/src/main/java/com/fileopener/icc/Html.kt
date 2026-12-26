package com.fileopener.icc

import android.content.Context

class Palette(val ink: String, val body: String, val muted: String, val canvas: String, val base: String, val grey: String, val border: String, val green: String) {
    companion object {
        private fun hex(c: Context, id: Int) = String.format("#%06X", 0xFFFFFF and c.color(id))
        fun of(c: Context) = Palette(hex(c, R.color.ink), hex(c, R.color.ink_body), hex(c, R.color.ink_muted), hex(c, R.color.canvas),
            hex(c, R.color.appbase), hex(c, R.color.grey100), hex(c, R.color.grey200), hex(c, R.color.green))
    }
}

object Html {
    fun esc(s: String): String {
        val b = StringBuilder(s.length + 16)
        for (ch in s) when (ch) {
            '<' -> b.append("&lt;"); '>' -> b.append("&gt;"); '&' -> b.append("&amp;"); '"' -> b.append("&quot;")
            else -> b.append(ch)
        }
        return b.toString()
    }

    fun page(p: Palette, body: String, kind: String = "doc"): String {
        val css = """
            *{box-sizing:border-box}
            html,body{margin:0;padding:0;background:${p.base};color:${p.ink};font-family:sans-serif;-webkit-text-size-adjust:100%}
            body{padding:12px}
            .paper{background:${p.canvas};border-radius:12px;padding:20px 18px;font-size:15px;line-height:1.6;word-wrap:break-word;overflow-wrap:anywhere;max-width:900px;margin:0 auto}
            .paper p{margin:0 0 10px}
            h1{font-size:22px;line-height:1.3;margin:6px 0 12px}
            h2{font-size:19px;line-height:1.3;margin:6px 0 10px}
            h3{font-size:16px;margin:6px 0 8px}
            img{max-width:100%;height:auto;border-radius:6px}
            table{border-collapse:collapse;margin:8px 0}
            .paper table{width:100%;font-size:14px}
            td,th{border:1px solid ${p.border};padding:6px 8px;vertical-align:top}
            .grid{background:${p.canvas};border-radius:12px;display:inline-block;min-width:100%}
            .grid table{margin:0;font-size:13px}
            .grid td{white-space:nowrap;max-width:420px;overflow:hidden;text-overflow:ellipsis}
            .grid th{background:${p.grey};color:${p.muted};font-weight:600;position:sticky;top:0;z-index:1}
            .grid td.rn{background:${p.grey};color:${p.muted};text-align:center;font-weight:600;position:sticky;left:0}
            .num{text-align:right}
            pre{margin:0;white-space:pre-wrap;word-break:break-word;font-family:monospace;font-size:13px;line-height:1.55}
            .code{background:${p.canvas};border-radius:12px;padding:14px}
            .k{color:${p.green}} .s{color:#C0392B} .t{color:#256FEF} .c{color:${p.muted}}
            .slide{background:${p.canvas};border-radius:12px;padding:22px 20px;min-height:56vw;max-width:900px;margin:0 auto;font-size:15px;line-height:1.5}
            .slide h2{font-size:22px;margin-bottom:14px}
            .slide p{margin:0 0 8px}
            .empty{color:${p.muted};text-align:center;padding:40px 0}
            td.sel{outline:2px solid ${p.green};outline-offset:-2px;background:rgba(49,134,22,.08)}
            .nogrid .grid td,.nogrid .grid th{border-color:transparent}
            .print .paper{width:794px;max-width:none;min-height:1123px;padding:72px 76px;margin:0 auto 18px;border-radius:2px;box-shadow:0 1px 6px rgba(0,0,0,.18)}
            .lightpage .paper,.lightpage .slide{background:#fff !important;color:#1f1f1f !important}
            .present{padding:0}
            .present .slide{max-width:none;min-height:100vh;border-radius:0;margin:0;display:flex;flex-direction:column;justify-content:center;padding:4vh 6vw;font-size:2.4vh}
            .present .slide h2{font-size:4.5vh}
            .thumbs{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:12px}
            .thumb{background:${p.canvas};border-radius:10px;overflow:hidden;border:2px solid transparent}
            .thumb.cur{border-color:${p.green}}
            .thumb .tin{height:96px;overflow:hidden;pointer-events:none}
            .thumb .tin .slide{zoom:.3;min-height:300px;border-radius:0}
            .pslide{position:relative;width:100%;overflow:hidden;container-type:inline-size;background:#fff;color:#000;font-family:Calibri,Carlito,'Segoe UI',Roboto,sans-serif;line-height:1.2;box-shadow:0 1px 4px rgba(0,0,0,.25)}
            .pslide .psp{position:absolute;margin:0;box-sizing:border-box;overflow:visible;word-wrap:break-word;overflow-wrap:break-word}
            .pslide img.psp{max-width:none;border-radius:0;object-fit:fill}
            .pslide .pp{margin:0;white-space:pre-wrap}
            .pslide table{border-collapse:collapse;margin:0}
            .pslide td{border:none}
            .deckview{padding:12px 10px 40px}
            .pwrap{max-width:900px;margin:0 auto 18px;position:relative}
            .pwrap .slide{margin:0}
            .pnum{font-size:12px;color:${p.muted};text-align:center;padding-top:6px}
            .present .pslide{width:min(100vw,calc(100vh * var(--r,1.7778)));position:absolute;top:50%;left:50%;transform:translate(-50%,-50%);box-shadow:none}
            body.present.pdeck{background:#000;height:100vh;overflow:hidden}
            .thumb .tin .pslide{box-shadow:none}
            .thumb .tin.ptin{height:auto}
            .thumb span{display:block;text-align:center;font-size:12px;color:${p.muted};padding:4px 0}
        """.trimIndent()
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>$css</style></head><body class=\"$kind\">$body</body></html>"
    }
}
