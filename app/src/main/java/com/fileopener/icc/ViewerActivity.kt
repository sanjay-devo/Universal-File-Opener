package com.fileopener.icc

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.Executors
import kotlin.math.min

class ViewerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_NAME = "name"
        const val EXTRA_MIME = "mime"
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var bar: TopBar
    private lateinit var content: FrameLayout
    private lateinit var progress: View
    private lateinit var findBar: View
    private lateinit var findText: EditText
    private lateinit var findCount: TextView
    private lateinit var bottomBar: View
    private lateinit var pageLabel: TextView

    private var uri: Uri? = null
    private var item: FileItem? = null
    private var kind: Kind? = null
    private var web: WebView? = null
    private var image: ZoomImageView? = null
    private var rendered: Rendered? = null
    private var page = 0

    // PDF
    private var pfd: ParcelFileDescriptor? = null
    private var pdf: PdfRenderer? = null
    private var pdfCount = 0
    private var pdfScale = 1f
    private var pdfBitmap: Bitmap? = null
    private var matches: List<Pair<Int, List<RectF>>> = emptyList()
    private var matchIdx = -1
    @Volatile private var destroyed = false

    override fun onCreate(s: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(s)
        setContentView(R.layout.activity_viewer)
        findViewById<View>(R.id.root).applySystemInsets()
        bar = TopBar(findViewById(R.id.root))
        bar.backTo(this)
        content = findViewById(R.id.content)
        progress = findViewById(R.id.progress)
        findBar = findViewById(R.id.findBar)
        findText = findViewById(R.id.findText)
        findCount = findViewById(R.id.findCount)
        bottomBar = findViewById(R.id.bottomBar)
        pageLabel = findViewById(R.id.pageLabel)
        findViewById<View>(R.id.btnPrev).setOnClickListener { go(page - 1) }
        findViewById<View>(R.id.btnNext).setOnClickListener { go(page + 1) }
        pageLabel.setOnClickListener { askPage() }
        findViewById<View>(R.id.openWith).setOnClickListener { openWith() }
        setupFind()
        start()
    }

    private fun start() {
        val u = when {
            intent.getStringExtra(EXTRA_URI) != null -> Uri.parse(intent.getStringExtra(EXTRA_URI))
            intent.action == Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> intent.data
        }
        if (u == null) { fail(R.string.no_access); return }
        uri = u
        val known = intent.getStringExtra(EXTRA_NAME)
        bar.title.text = known ?: ""
        io.execute {
            val f = Storage.describe(this, u).let { d ->
                if (known != null) d.copy(name = known, mime = d.mime ?: intent.getStringExtra(EXTRA_MIME)) else d
            }.let { if (it.mime == null) it.copy(mime = intent.type) else it }
            main.post {
                if (destroyed) return@post
                item = f
                kind = f.kind
                bar.title.text = f.name
                bar.action(bar.a3, R.drawable.ic_info, R.string.info) { showInfo() }
                if (u.scheme == "content" || u.scheme == "file") Prefs.addRecent(f)
                load()
            }
        }
    }

    private fun load() {
        val k = kind ?: run { fail(R.string.not_supported); return }
        val u = uri ?: return
        progress.visibility = View.VISIBLE
        when (k) {
            Kind.BITMAP, Kind.GIF -> loadImage(u, k)
            Kind.PDF -> loadPdf(u)
            else -> io.execute {
                val r = try { convert(u, k) } catch (t: Throwable) { main.post { failFor(t) }; return@execute }
                main.post { if (!destroyed) show(r) }
            }
        }
    }

    private fun open(u: Uri): InputStream = contentResolver.openInputStream(u) ?: throw FileNotFoundException()

    private fun readBytes(u: Uri, limit: Int): Pair<ByteArray, Boolean> = open(u).use { s ->
        val buf = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(32768); var n = 0; var trunc = false
        while (true) {
            val r = s.read(tmp); if (r < 0) break
            val take = min(r, limit - n); buf.write(tmp, 0, take); n += take
            if (n >= limit) { trunc = s.read() >= 0; break }
        }
        buf.toByteArray() to trunc
    }

    private fun decodeText(b: ByteArray): String = when {
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> String(b, 3, b.size - 3, Charsets.UTF_8)
        else -> String(b, Charsets.UTF_8).let { s -> if (s.count { it == '\uFFFD' } > s.length / 50 + 2) String(b, charset("windows-1252")) else s }
    }

    private fun convert(u: Uri, k: Kind): Rendered {
        val pal = Palette.of(this)
        val name = item?.name ?: ""
        return when (k) {
            Kind.DOCX -> Office.docx(open(u).use { Office.readZip(it) }, pal)
            Kind.ODT -> Office.odt(open(u).use { Office.readZip(it) }, pal)
            Kind.XLSX -> Office.xlsx(open(u).use { Office.readZip(it) }, pal)
            Kind.ODS -> Office.ods(open(u).use { Office.readZip(it) }, pal)
            Kind.PPTX -> Office.pptx(open(u).use { Office.readZip(it) }, pal)
            Kind.ODP -> Office.odp(open(u).use { Office.readZip(it) }, pal)
            Kind.DOC -> legacyOrZip(u, pal) { Legacy.doc(it, pal) }
            Kind.XLS -> legacyOrZip(u, pal) { Legacy.xls(it, pal) }
            Kind.PPT -> legacyOrZip(u, pal) { Legacy.ppt(it, pal) }
            Kind.RTF -> { val (b, _) = readBytes(u, 20 * 1024 * 1024); Office.rtf(String(b, charset("windows-1252")), pal) }
            Kind.CSV -> { val (b, t) = readBytes(u, Office.MAX_TEXT); Office.csv(decodeText(b), name, pal, t) }
            Kind.HTML -> { val (b, t) = readBytes(u, Office.MAX_TEXT); Rendered(listOf(decodeText(b)), notice = if (t) R.string.too_large else null) }
            Kind.SVG -> {
                val (b, _) = readBytes(u, 8 * 1024 * 1024)
                val svg = decodeText(b).replaceFirst(Regex("<\\?xml[^>]*>"), "")
                Rendered(listOf("<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>html,body{margin:0;height:100%;background:${pal.base}}body{display:flex;align-items:center;justify-content:center}svg{max-width:100%;max-height:100vh;height:auto;background:#fff}</style></head><body>$svg</body></html>"))
            }
            else -> { val (b, t) = readBytes(u, Office.MAX_TEXT); Office.text(decodeText(b), k, pal, t) }
        }
    }

    /** Some .doc/.xls/.ppt files are really OOXML zips or plain text; handle both. */
    private fun legacyOrZip(u: Uri, pal: Palette, fn: (ByteArray) -> Rendered): Rendered {
        val (b, _) = readBytes(u, 100 * 1024 * 1024)
        if (b.size > 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()) {
            val zip = Office.readZip(b.inputStream())
            return when {
                zip.containsKey("word/document.xml") -> Office.docx(zip, pal)
                zip.containsKey("xl/workbook.xml") -> Office.xlsx(zip, pal)
                zip.containsKey("ppt/presentation.xml") -> Office.pptx(zip, pal)
                else -> throw UnsupportedFile()
            }
        }
        if (b.size > 5 && String(b, 0, 5) == "{\\rtf") return Office.rtf(String(b, charset("windows-1252")), pal)
        return fn(b)
    }

    // ---------- HTML pages ----------
    @SuppressLint("SetJavaScriptEnabled")
    private fun webView(): WebView {
        web?.let { return it }
        val w = WebView(this)
        w.setBackgroundColor(color(R.color.appbase))
        w.settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            loadWithOverviewMode = false
            useWideViewPort = true
        }
        w.isVerticalScrollBarEnabled = true
        w.setFindListener { active, total, done -> if (done) findCount.text = if (total == 0) getString(R.string.no_matches) else "${active + 1}/$total" }
        content.addView(w, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        return w
    }

    private fun show(r: Rendered) {
        progress.visibility = View.GONE
        rendered = r
        r.notice?.let { findViewById<TextView>(R.id.notice).apply { setText(it); visibility = View.VISIBLE } }
        webView()
        if (kind != Kind.SVG) bar.action(bar.a2, R.drawable.ic_search, R.string.find) { openFind() }
        when (r.mode) {
            Rendered.Mode.PAGED -> if (r.pages.size > 1) bottomBar.visibility = View.VISIBLE
            Rendered.Mode.TABS -> if (r.pages.size > 1) buildTabs(r.labels)
            else -> {}
        }
        go(0)
    }

    private fun buildTabs(labels: List<String>) {
        findViewById<View>(R.id.tabsScroll).visibility = View.VISIBLE
        val tabs = findViewById<LinearLayout>(R.id.tabs)
        val d = resources.displayMetrics.density
        labels.forEachIndexed { i, l ->
            val t = TextView(this).apply {
                text = l; textSize = 13f; setTextColor(color(R.color.ink)); setBackgroundResource(R.drawable.bg_chip)
                typeface = resources.getFont(R.font.bvp_semibold)
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0); gravity = android.view.Gravity.CENTER
                maxLines = 1; isClickable = true; setOnClickListener { go(i) }
            }
            tabs.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (36 * d).toInt()).apply { marginStart = (4 * d).toInt(); marginEnd = (4 * d).toInt() })
        }
    }

    private fun go(i: Int) {
        if (pdf != null) { showPdfPage(i); return }
        val r = rendered ?: return
        if (i !in r.pages.indices) return
        page = i
        web?.clearMatches()
        if (findBar.visibility == View.VISIBLE) findCount.text = ""
        web?.loadDataWithBaseURL(null, r.pages[i], "text/html", "utf-8", null)
        pageLabel.text = "${i + 1} / ${r.pages.size}"
        findViewById<View>(R.id.btnPrev).isEnabled = i > 0
        findViewById<View>(R.id.btnNext).isEnabled = i < r.pages.size - 1
        val tabs = findViewById<LinearLayout>(R.id.tabs)
        for (k in 0 until tabs.childCount) tabs.getChildAt(k).isSelected = k == i
        (tabs.getChildAt(i))?.let { t -> findViewById<View>(R.id.tabsScroll).post { findViewById<android.widget.HorizontalScrollView>(R.id.tabsScroll).smoothScrollTo(t.left - t.width, 0) } }
    }

    // ---------- Images ----------
    private fun imageView(): ZoomImageView {
        image?.let { return it }
        val v = ZoomImageView(this)
        content.addView(v, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        image = v
        return v
    }

    private fun loadImage(u: Uri, k: Kind) {
        val dm = resources.displayMetrics
        val maxDim = min(4096, maxOf(dm.widthPixels, dm.heightPixels) * 2)
        io.execute {
            val d: Drawable? = try {
                if (Build.VERSION.SDK_INT >= 28) {
                    val src = ImageDecoder.createSource(contentResolver, u)
                    ImageDecoder.decodeDrawable(src) { dec, info, _ ->
                        val w = info.size.width; val h = info.size.height
                        val big = maxOf(w, h)
                        if (big > maxDim) { val f = maxDim.toFloat() / big; dec.setTargetSize((w * f).toInt().coerceAtLeast(1), (h * f).toInt().coerceAtLeast(1)) }
                        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                } else {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    open(u).use { BitmapFactory.decodeStream(it, null, o) }
                    var sample = 1
                    while (maxOf(o.outWidth, o.outHeight) / sample > maxDim) sample *= 2
                    val bmp = open(u).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                    bmp?.let { android.graphics.drawable.BitmapDrawable(resources, it) }
                }
            } catch (t: Throwable) { main.post { failFor(t) }; return@execute }
            main.post {
                if (destroyed) return@post
                progress.visibility = View.GONE
                if (d == null) { fail(R.string.corrupted); return@post }
                val v = imageView()
                v.setImageDrawable(d)
                if (Build.VERSION.SDK_INT >= 28 && d is AnimatedImageDrawable) d.start()
                bar.action(bar.a1, R.drawable.ic_rotate_right, R.string.rotate) { v.rotate() }
                bar.action(bar.a2, R.drawable.ic_fit_screen, R.string.fit) { v.fit() }
            }
        }
    }

    // ---------- PDF ----------
    private fun loadPdf(u: Uri) {
        io.execute {
            try {
                val fd = try {
                    contentResolver.openFileDescriptor(u, "r")!!.also { PdfRenderer(it).close() }
                    contentResolver.openFileDescriptor(u, "r")!!
                } catch (e: SecurityException) { throw e } catch (e: Exception) {
                    if (e is FileNotFoundException) throw e
                    val tmp = File(cacheDir, "view.pdf")
                    open(u).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                val r = PdfRenderer(fd)
                pfd = fd; pdf = r; pdfCount = r.pageCount
                main.post {
                    if (destroyed) return@post
                    progress.visibility = View.GONE
                    if (pdfCount == 0) { fail(R.string.corrupted); return@post }
                    val v = imageView()
                    v.setBackgroundColor(color(R.color.appbase))
                    v.onSwipe = { dir -> go(page + dir) }
                    bottomBar.visibility = View.VISIBLE
                    if (pdfTextSupported()) {
                        bar.action(bar.a1, R.drawable.ic_description, R.string.page_text) { showPageText() }
                        bar.action(bar.a2, R.drawable.ic_search, R.string.find) { openFind() }
                    }
                    content.post { showPdfPage(0) }
                }
            } catch (t: Throwable) {
                main.post { failFor(t) }
            }
        }
    }

    private fun pdfTextSupported(): Boolean =
        Build.VERSION.SDK_INT >= 35 || (Build.VERSION.SDK_INT >= 30 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13)

    private fun showPdfPage(i: Int) {
        if (i !in 0 until pdfCount) return
        page = i
        pageLabel.text = "${i + 1} / $pdfCount"
        findViewById<View>(R.id.btnPrev).isEnabled = i > 0
        findViewById<View>(R.id.btnNext).isEnabled = i < pdfCount - 1
        val targetW = min(2480, (content.width.coerceAtLeast(720) * 2))
        io.execute {
            val r = pdf ?: return@execute
            val bmp = try {
                synchronized(r) {
                    r.openPage(i).use { p ->
                        var scale = targetW.toFloat() / p.width
                        if (p.width * scale * p.height * scale > 14_000_000) scale = kotlin.math.sqrt(14_000_000f / (p.width * p.height))
                        val b = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        b.eraseColor(Color.WHITE)
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        pdfScale = scale
                        b
                    }
                }
            } catch (t: Throwable) { null }
            main.post {
                if (destroyed || page != i) { bmp?.recycle(); return@post }
                if (bmp == null) return@post
                val v = imageView()
                val old = pdfBitmap
                v.setImageBitmap(bmp)
                pdfBitmap = bmp
                old?.takeIf { it != bmp }?.recycle()
                applyHighlights()
            }
        }
    }

    private fun applyHighlights() {
        val m = matches.getOrNull(matchIdx)
        image?.highlights = if (m != null && m.first == page) m.second.map { RectF(it.left * pdfScale, it.top * pdfScale, it.right * pdfScale, it.bottom * pdfScale) } else emptyList()
    }

    @SuppressLint("NewApi")
    private fun pdfSearch(q: String) {
        val r = pdf ?: return
        findCount.text = "…"
        io.execute {
            val found = ArrayList<Pair<Int, List<RectF>>>()
            try {
                synchronized(r) {
                    for (i in 0 until pdfCount) r.openPage(i).use { p -> p.searchText(q).forEach { found += i to it.bounds } }
                }
            } catch (_: Throwable) { }
            main.post {
                matches = found
                matchIdx = found.indexOfFirst { it.first >= page }.let { if (it < 0 && found.isNotEmpty()) 0 else it }
                updatePdfMatch()
            }
        }
    }

    private fun updatePdfMatch() {
        findCount.text = if (matches.isEmpty()) getString(R.string.no_matches) else "${matchIdx + 1}/${matches.size}"
        val m = matches.getOrNull(matchIdx) ?: run { applyHighlights(); return }
        if (m.first != page) showPdfPage(m.first) else applyHighlights()
    }

    @SuppressLint("NewApi")
    private fun showPageText() {
        val r = pdf ?: return
        val i = page
        io.execute {
            val text = try { synchronized(r) { r.openPage(i).use { p -> p.textContents.joinToString("\n") { it.text } } } } catch (_: Throwable) { "" }
            main.post {
                if (destroyed) return@post
                val d = resources.displayMetrics.density
                val tv = TextView(this).apply {
                    this.text = text.ifBlank { "—" }; setTextIsSelectable(true); textSize = 14f; setTextColor(color(R.color.ink))
                    setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0)
                }
                val sv = android.widget.ScrollView(this).apply { addView(tv) }
                MaterialAlertDialogBuilder(this).setTitle("${getString(R.string.page_text)} · ${i + 1}").setView(sv)
                    .setPositiveButton(R.string.copy) { _, _ ->
                        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("text", text))
                    }.setNegativeButton(R.string.cancel, null).show()
            }
        }
    }

    // ---------- Find ----------
    private fun setupFind() {
        findText.setOnEditorActionListener { _, a, e ->
            if (a == EditorInfo.IME_ACTION_SEARCH || e?.keyCode == KeyEvent.KEYCODE_ENTER) { runFind(); true } else false
        }
        findViewById<View>(R.id.findNext).setOnClickListener { step(true) }
        findViewById<View>(R.id.findPrev).setOnClickListener { step(false) }
        findViewById<View>(R.id.findClose).setOnClickListener { closeFind() }
    }

    private fun openFind() {
        findBar.visibility = View.VISIBLE
        findText.requestFocus()
        getSystemService(InputMethodManager::class.java)?.showSoftInput(findText, 0)
    }

    private fun closeFind() {
        findBar.visibility = View.GONE
        findText.setText(""); findCount.text = ""
        web?.clearMatches()
        matches = emptyList(); matchIdx = -1; applyHighlights()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(findText.windowToken, 0)
    }

    private fun runFind() {
        val q = findText.text.toString().trim()
        if (q.isEmpty()) return
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(findText.windowToken, 0)
        if (pdf != null) pdfSearch(q) else web?.findAllAsync(q)
    }

    private fun step(forward: Boolean) {
        if (pdf != null) {
            if (matches.isEmpty()) { runFind(); return }
            matchIdx = (matchIdx + (if (forward) 1 else -1) + matches.size) % matches.size
            updatePdfMatch()
        } else web?.findNext(forward)
    }

    // ---------- Misc ----------
    private fun askPage() {
        val total = pdf?.let { pdfCount } ?: rendered?.pages?.size ?: return
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "1 – $total"; setText((page + 1).toString()); selectAll() }
        val d = resources.displayMetrics.density
        val wrap = FrameLayout(this).apply { setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0); addView(input) }
        MaterialAlertDialogBuilder(this).setTitle(R.string.go_to_page).setView(wrap)
            .setPositiveButton(R.string.go) { _, _ -> input.text.toString().toIntOrNull()?.let { go((it - 1).coerceIn(0, total - 1)) } }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun showInfo() {
        val f = item ?: return
        val type = Kind.ext(f.name).uppercase().ifEmpty { f.mime ?: getString(R.string.unknown) }
        val msg = buildString {
            append(getString(R.string.name)).append(": ").append(f.name).append("\n\n")
            append(getString(R.string.format)).append(": ").append(type).append("\n\n")
            append(getString(R.string.size)).append(": ").append(if (f.size > 0) formatSize(f.size) else getString(R.string.unknown)).append("\n\n")
            append(getString(R.string.modified)).append(": ").append(formatDate(this@ViewerActivity, f.modified).ifEmpty { getString(R.string.unknown) })
        }
        MaterialAlertDialogBuilder(this).setTitle(R.string.info).setMessage(msg).setPositiveButton(R.string.ok, null).show()
    }

    private fun failFor(t: Throwable) {
        if (destroyed) return
        fail(when (t) {
            is SecurityException, is FileNotFoundException -> R.string.no_access
            is UnsupportedFile -> R.string.not_supported
            is OutOfMemoryError -> R.string.too_large
            else -> R.string.corrupted
        })
    }

    private fun fail(msg: Int) {
        progress.visibility = View.GONE
        bottomBar.visibility = View.GONE
        findViewById<View>(R.id.error).visibility = View.VISIBLE
        findViewById<TextView>(R.id.errorSub).setText(msg)
        findViewById<View>(R.id.openWith).visibility = if (uri != null && msg != R.string.no_access) View.VISIBLE else View.GONE
        bar.a1.visibility = View.GONE; bar.a2.visibility = View.GONE
    }

    private fun openWith() {
        val u = uri ?: return
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, item?.mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(i, getString(R.string.open_with))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ViewerActivity::class.java)))
        runCatching { startActivity(chooser) }
    }

    override fun onDestroy() {
        destroyed = true
        super.onDestroy()
        web?.destroy()
        io.execute {
            runCatching { pdf?.let { synchronized(it) { it.close() } } }
            runCatching { pfd?.close() }
        }
        io.shutdown()
    }
}
