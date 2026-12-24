package com.fileopener.icc

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Read-only viewers for ZIP, CBZ, EPUB and APK. Nothing is extracted to storage. */
object Archive {
    private const val MAX_ENTRY = 24L * 1024 * 1024
    private const val MAX_COMIC_TOTAL = 80L * 1024 * 1024

    private fun ZipInputStream.readEntry(limit: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(32768); var n = 0L
        while (true) {
            val r = read(buf); if (r < 0) break
            n += r; if (n > limit) return null
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    /** Lists entries with their sizes. Safe against zip-slip since nothing is written. */
    fun zip(input: InputStream, pal: Palette): Rendered {
        data class E(val name: String, val size: Long, val dir: Boolean)
        val list = ArrayList<E>()
        var total = 0L
        ZipInputStream(input.buffered()).use { z ->
            while (list.size < 5000) {
                val e = runCatching { z.nextEntry }.getOrNull() ?: break
                var size = e.size
                if (size < 0 && !e.isDirectory) {
                    // size unknown in local header: count bytes without keeping them
                    val buf = ByteArray(32768); var n = 0L
                    while (true) { val r = z.read(buf); if (r < 0) break; n += r }
                    size = n
                }
                if (!e.isDirectory) total += size
                list += E(e.name, size, e.isDirectory)
            }
        }
        if (list.isEmpty()) return Rendered(listOf(Html.page(pal, "<div class=\"empty\">Empty archive</div>")))
        val files = list.count { !it.dir }
        val sb = StringBuilder()
        sb.append("<div class=\"paper\"><p><b>").append(files).append(" files</b> · ").append(Html.esc(formatSize(total))).append(" uncompressed</p>")
        sb.append("<table><tr><th style=\"text-align:left\">Name</th><th>Size</th></tr>")
        list.sortedBy { it.name.lowercase() }.forEach {
            sb.append("<tr><td>").append(if (it.dir) "📁 " else "").append(Html.esc(it.name)).append("</td><td class=\"num\">")
                .append(if (it.dir) "" else Html.esc(formatSize(it.size))).append("</td></tr>")
        }
        sb.append("</table></div>")
        return Rendered(listOf(Html.page(pal, sb.toString())), notice = R.string.archive_note)
    }

    /** Comic book: one page per image, in name order. */
    fun cbz(input: InputStream, pal: Palette): Rendered {
        val pages = sortedMapOf<String, String>(String.CASE_INSENSITIVE_ORDER)
        var total = 0L; var truncated = false
        ZipInputStream(input.buffered()).use { z ->
            while (true) {
                val e = runCatching { z.nextEntry }.getOrNull() ?: break
                if (e.isDirectory) continue
                val ext = Kind.ext(e.name)
                val mime = when (ext) { "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; "bmp" -> "image/bmp"; else -> null } ?: continue
                val b = z.readEntry(MAX_ENTRY) ?: continue
                total += b.size
                if (total > MAX_COMIC_TOTAL) { truncated = true; break }
                pages[e.name] = "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>html,body{margin:0;background:${pal.base}}img{display:block;width:100%;height:auto}</style></head><body><img src=\"data:$mime;base64,${Base64.encodeToString(b, Base64.NO_WRAP)}\"></body></html>"
            }
        }
        if (pages.isEmpty()) throw UnsupportedFile()
        return Rendered(pages.values.toList(), mode = Rendered.Mode.PAGED, notice = if (truncated) R.string.too_large else null)
    }

    /** EPUB: follows container.xml → OPF spine, shows each chapter as a page with inline images. */
    fun epub(zip: Map<String, ByteArray>, pal: Palette): Rendered {
        val container = zip["META-INF/container.xml"]?.let { String(it) } ?: throw UnsupportedFile()
        val opfPath = Regex("full-path=\"([^\"]+)\"").find(container)?.groupValues?.get(1) ?: throw UnsupportedFile()
        val opf = zip[opfPath]?.let { String(it) } ?: throw UnsupportedFile()
        val base = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val items = HashMap<String, Pair<String, String>>() // id -> (href, media-type)
        Regex("<(?:\\w+:)?item\\b[^>]*>").findAll(opf).forEach { m ->
            val t = m.value
            val id = Regex("\\bid=\"([^\"]+)\"").find(t)?.groupValues?.get(1) ?: return@forEach
            val href = Regex("\\bhref=\"([^\"]+)\"").find(t)?.groupValues?.get(1) ?: return@forEach
            val type = Regex("media-type=\"([^\"]+)\"").find(t)?.groupValues?.get(1) ?: ""
            items[id] = java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") to type
        }
        val title = Regex("<dc:title[^>]*>([\\s\\S]*?)</dc:title>").find(opf)?.groupValues?.get(1)?.trim() ?: ""
        val spine = Regex("<(?:\\w+:)?itemref\\b[^>]*idref=\"([^\"]+)\"").findAll(opf).map { it.groupValues[1] }.toList()
        val pages = ArrayList<String>()
        var budget = 40L * 1024 * 1024
        for (id in spine) {
            val (href, _) = items[id] ?: continue
            val path = normalize(base + href)
            val raw = zip[path]?.let { String(it, Charsets.UTF_8) } ?: continue
            var body = Regex("<body[^>]*>([\\s\\S]*)</body>", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1) ?: raw
            body = body.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
                .replace(Regex("<(iframe|object|embed|form)\\b[\\s\\S]*?(</\\1>|/>)", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\son\\w+=\"[^\"]*\"", RegexOption.IGNORE_CASE), "")
            val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            body = body.replace(Regex("(<(?:img|image)\\b[^>]*?(?:src|xlink:href)=\")([^\"]+)(\")", RegexOption.IGNORE_CASE)) { m ->
                val p = normalize(dir + java.net.URLDecoder.decode(m.groupValues[2].replace("+", "%2B"), "UTF-8"))
                val b = zip[p]
                if (b == null || b.size > budget) m.value else {
                    budget -= b.size
                    val mime = when (Kind.ext(p)) { "png" -> "image/png"; "gif" -> "image/gif"; "svg" -> "image/svg+xml"; "webp" -> "image/webp"; else -> "image/jpeg" }
                    m.groupValues[1] + "data:$mime;base64," + Base64.encodeToString(b, Base64.NO_WRAP) + m.groupValues[3]
                }
            }
            body = body.replace(Regex("<a\\b([^>]*)href=\"[^\"]*\"", RegexOption.IGNORE_CASE), "<a$1")
            if (body.isNotBlank()) pages += Html.page(pal, "<div class=\"paper\">$body</div>")
        }
        if (pages.isEmpty()) throw UnsupportedFile()
        if (title.isNotEmpty()) pages[0] = pages[0].replaceFirst("<div class=\"paper\">", "<div class=\"paper\"><h1>${Html.esc(title)}</h1>")
        return Rendered(pages, mode = Rendered.Mode.PAGED)
    }

    private fun normalize(p: String): String {
        val out = ArrayList<String>()
        p.split('/').forEach { s -> when (s) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1); else -> out += s } }
        return out.joinToString("/")
    }

    /** APK: package metadata via PackageManager. Needs a temporary copy, deleted right after. */
    fun apk(c: Context, input: InputStream, pal: Palette): Rendered {
        val tmp = File(c.cacheDir, "inspect.apk")
        try {
            input.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            val pm = c.packageManager
            @Suppress("DEPRECATION")
            val info = (if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(tmp.path, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
                else pm.getPackageArchiveInfo(tmp.path, PackageManager.GET_PERMISSIONS)) ?: throw UnsupportedFile()
            val app = info.applicationInfo
            app?.sourceDir = tmp.path; app?.publicSourceDir = tmp.path
            val label = runCatching { app?.loadLabel(pm)?.toString() }.getOrNull() ?: info.packageName
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            val installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
            val rows = mutableListOf(
                "App name" to label,
                "Package" to info.packageName,
                "Version" to "${info.versionName ?: "?"} ($code)",
                "Min Android API" to (app?.minSdkVersion?.toString() ?: "?"),
                "Target API" to (app?.targetSdkVersion?.toString() ?: "?"),
                "File size" to formatSize(tmp.length()),
                "Installed on this device" to (installed?.let { "Yes, version ${it.versionName}" } ?: "No")
            )
            val sb = StringBuilder("<div class=\"paper\"><h2>").append(Html.esc(label)).append("</h2><table>")
            rows.forEach { (k, v) -> sb.append("<tr><th style=\"text-align:left\">").append(Html.esc(k)).append("</th><td>").append(Html.esc(v ?: "?")).append("</td></tr>") }
            sb.append("</table>")
            val perms = info.requestedPermissions?.toList().orEmpty()
            sb.append("<h3>Permissions (").append(perms.size).append(")</h3>")
            if (perms.isEmpty()) sb.append("<p>None</p>") else {
                sb.append("<pre>"); perms.sorted().forEach { sb.append(Html.esc(it)).append('\n') }; sb.append("</pre>")
            }
            sb.append("</div>")
            return Rendered(listOf(Html.page(pal, sb.toString())), notice = R.string.apk_note)
        } finally {
            tmp.delete()
        }
    }
}
