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
    /** Rendered PDF pages kept in memory so turning a page is instant; neighbours are pre-rendered. */
    private val pdfCache = object : android.util.LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt().coerceAtLeast(24 shl 20)) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val pdfIo = Executors.newSingleThreadExecutor()
    private val pdfPending = java.util.Collections.synchronizedSet(HashSet<Int>())
    private var pdfTargetW = 0
    private var findToken = 0
    private var matches: List<Pair<Int, List<RectF>>> = emptyList()
    private var matchIdx = -1
    @Volatile private var destroyed = false
    /** Set when the file itself is gone or unreadable (not a format problem). */
    private var missing = FileState.OK
    private var fullscreen = false
    private var savedVis = IntArray(3)
    private var notices = ArrayList<String>()

    private class PasswordNeeded : Exception()

    // ---------- Google-apps-style view modes ----------
    private enum class VMode { DOC, SHEET, SLIDE, CODE, OTHER }
    private val vmode: VMode get() = when {
        kind == Kind.EPUB -> VMode.DOC
        kind == Kind.CBZ || kind == Kind.ZIP || kind == Kind.APK || kind == Kind.HTML || kind == Kind.SVG -> VMode.OTHER
        kind?.category == Category.DOC -> VMode.DOC
        kind?.category == Category.SHEET -> VMode.SHEET
        kind?.category == Category.SLIDE -> VMode.SLIDE
        kind?.category == Category.TEXT -> VMode.CODE
        else -> VMode.OTHER
    }
    /** JS only for pages this app generated from escaped content; raw HTML/SVG files stay script-free. */
    private val jsAllowed: Boolean get() = kind != Kind.HTML && kind != Kind.SVG
    private var printLayout = false
    private var lightPage = false
    private var gridlines = true
    private var presenting = false
    private var slideGrid = false
    /** Slides shown as one vertical deck (Google Slides style); go() scrolls instead of reloading. */
    private var deckLoaded = false
    private var pendingScroll = -1

    private val toolsJs = """
        (function(){
          document.querySelectorAll('a[href]').forEach(function(a){ if(/^\s*javascript:/i.test(a.getAttribute('href'))) a.removeAttribute('href'); });
          var hs=document.querySelectorAll('h1,h2,h3,h4'); for(var i=0;i<hs.length;i++) hs[i].id='fo_h'+i;
          var g=document.querySelector('.grid table');
          if(g && window.FO && !g.foBound){ g.foBound=1; g.addEventListener('click',function(e){
            var td=e.target.closest('td'); if(!td||td.classList.contains('rn')) return;
            var o=document.querySelector('td.sel'); if(o) o.classList.remove('sel'); td.classList.add('sel');
            var h=g.rows[0].cells[td.cellIndex]; FO.cell((h?h.textContent:'')+td.parentNode.cells[0].textContent, td.textContent);
          }); }
          var dk=document.querySelector('.deckview');
          if(dk && window.FO && !document.foDeck){ document.foDeck=1; var last=-1, tm=0;
            window.addEventListener('scroll',function(){ if(tm) return; tm=setTimeout(function(){ tm=0;
              var w=document.querySelectorAll('.pwrap'), mid=window.innerHeight*0.4, cur=0;
              for(var i=0;i<w.length;i++){ if(w[i].getBoundingClientRect().top<=mid) cur=i; else break; }
              if(cur!==last){ last=cur; FO.cur(cur); } },120); },{passive:true}); }
          if(window.FO && !document.foTap){ document.foTap=1; document.addEventListener('click',function(e){
            if(document.body.classList.contains('present')) FO.tap(e.clientX/window.innerWidth);
          }); }
        })();
    """.trimIndent()

    private fun js(code: String, cb: ((String?) -> Unit)? = null) { web?.evaluateJavascript(code) { cb?.invoke(it) } }

    private fun applyPageState() {
        if (!jsAllowed) return
        val cls = listOfNotNull(
            if (printLayout && vmode == VMode.DOC) "print" else null,
            if (lightPage) "lightpage" else null,
            if (!gridlines) "nogrid" else null,
            if (presenting) "present" else null
        ).joinToString(" ")
        js(toolsJs)
        js("document.body.classList.remove('print','lightpage','nogrid','present');" +
            (if (cls.isNotEmpty()) "document.body.classList.add(${cls.split(' ').joinToString(",") { "'$it'" }});" else "") +
            (if (printLayout && vmode == VMode.DOC) "document.body.style.zoom=Math.min(1,(window.innerWidth)/(794+24));" else "document.body.style.zoom='';"))
    }

    inner class Bridge {
        @android.webkit.JavascriptInterface fun cell(ref: String, value: String) { main.post { showCell(ref, value) } }
        @android.webkit.JavascriptInterface fun slide(i: Int) { main.post { slideGrid = false; bottomBar.visibility = if ((rendered?.pages?.size ?: 0) > 1 && !fullscreen) View.VISIBLE else bottomBar.visibility; go(i) } }
        @android.webkit.JavascriptInterface fun cur(i: Int) { main.post { if (deckLoaded && !presenting && i != page && i in (rendered?.pages?.indices ?: IntRange.EMPTY)) { page = i; pageUi(i) } } }
        @android.webkit.JavascriptInterface fun tap(x: Float) { main.post { if (presenting) { if (x < 0.3f) go(page - 1) else go(page + 1) } } }
    }

    private fun showCell(ref: String, value: String) {
        findViewById<View>(R.id.cellBar).visibility = View.VISIBLE
        findViewById<TextView>(R.id.cellRef).text = ref
        findViewById<TextView>(R.id.cellValue).text = value
    }

    /** Sets up the top bar for the kind of document, like the Google apps in view mode. */
    private fun setupToolbar() {
        when (vmode) {
            VMode.DOC -> {
                bar.action(bar.a1, R.drawable.ic_toc, R.string.outline) { showOutline() }
                bar.action(bar.a2, R.drawable.ic_search, R.string.find) { openFind() }
            }
            VMode.SHEET -> {
                bar.action(bar.a1, R.drawable.ic_table_chart, R.string.go_to_cell) { askCell() }
                bar.action(bar.a2, R.drawable.ic_search, R.string.find) { openFind() }
            }
            VMode.SLIDE -> {
                bar.action(bar.a1, R.drawable.ic_grid_view, R.string.slide_grid) { toggleSlideGrid() }
                bar.action(bar.a2, R.drawable.ic_play, R.string.present) { setPresenting(true) }
            }
            else -> if (kind != Kind.SVG) bar.action(bar.a2, R.drawable.ic_search, R.string.find) { openFind() }
        }
    }

    private fun showOutline() {
        js("JSON.stringify(Array.prototype.map.call(document.querySelectorAll('h1,h2,h3,h4'),function(h){return [h.tagName, h.textContent.trim().substring(0,140)];}))") { res ->
            val arr = runCatching { org.json.JSONArray(org.json.JSONTokener(res).nextValue() as String) }.getOrNull()
            val items = ArrayList<Pair<Int, String>>()
            if (arr != null) for (i in 0 until arr.length()) {
                val e = arr.getJSONArray(i); val t = e.getString(1); if (t.isNotBlank()) items += i to ("    ".repeat((e.getString(0).last() - '1').coerceIn(0, 3)) + t)
            }
            val b = MaterialAlertDialogBuilder(this).setTitle(R.string.outline)
            if (items.isEmpty()) b.setMessage(R.string.no_outline).setPositiveButton(R.string.ok, null).show()
            else b.setItems(items.map { it.second }.toTypedArray()) { _, w -> js("var e=document.getElementById('fo_h${items[w].first}'); if(e) e.scrollIntoView();") }
                .setNegativeButton(R.string.cancel, null).show()
        }
    }

    private fun showWordCount() {
        js("(function(){var t=(document.body.innerText||'');var w=t.trim()?t.trim().split(/\\s+/).length:0;return JSON.stringify([w,t.length,t.replace(/\\s/g,'').length]);})()") { res ->
            val a = runCatching { org.json.JSONArray(org.json.JSONTokener(res).nextValue() as String) }.getOrNull() ?: return@js
            val pages = rendered?.pages?.size ?: 1
            val scope = if (pages > 1) "\n\n" + getString(R.string.count_scope, page + 1, pages) else ""
            val msg = getString(R.string.words) + ": " + "%,d".format(a.getInt(0)) + "\n" +
                getString(R.string.characters) + ": " + "%,d".format(a.getInt(1)) + "\n" +
                getString(R.string.characters_no_spaces) + ": " + "%,d".format(a.getInt(2)) + scope
            MaterialAlertDialogBuilder(this).setTitle(R.string.word_count).setMessage(msg).setPositiveButton(R.string.ok, null).show()
        }
    }

    private fun askTextSize() {
        val opts = intArrayOf(75, 90, 100, 115, 130, 150, 175, 200)
        val cur = opts.indexOfFirst { it == Prefs.textZoom }.coerceAtLeast(2)
        MaterialAlertDialogBuilder(this).setTitle(R.string.text_size)
            .setSingleChoiceItems(opts.map { "$it%" }.toTypedArray(), cur) { d, w -> Prefs.textZoom = opts[w]; web?.settings?.textZoom = opts[w]; d.dismiss() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun askCell() {
        val input = EditText(this).apply { hint = "A1"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; setSingleLine() }
        val d = resources.displayMetrics.density
        val wrap = FrameLayout(this).apply { setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0); addView(input) }
        MaterialAlertDialogBuilder(this).setTitle(R.string.go_to_cell).setView(wrap)
            .setPositiveButton(R.string.go) { _, _ ->
                val m = Regex("^\\s*([A-Za-z]{1,3})\\s*(\\d{1,7})\\s*$").find(input.text.toString()) ?: return@setPositiveButton
                var col = 0; m.groupValues[1].uppercase().forEach { col = col * 26 + (it - 'A' + 1) }
                val row = m.groupValues[2].toInt()
                js("(function(){var g=document.querySelector('.grid table'); if(!g) return; var r=g.rows[$row]; if(!r) return; var c=r.cells[$col]; if(!c) return;" +
                    "c.scrollIntoView({block:'center',inline:'center'}); c.click();})()")
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun toggleSlideGrid() {
        val r = rendered ?: return
        if (slideGrid) { slideGrid = false; go(page); return }
        slideGrid = true
        deckLoaded = false
        val pal = Palette.of(this)
        val sb = StringBuilder("<div class=\"thumbs\">")
        r.pages.forEachIndexed { i, html ->
            val body = html.substringAfter("<body", "").substringAfter('>').substringBeforeLast("</body>")
            sb.append("<div class=\"thumb").append(if (i == page) " cur" else "").append("\" onclick=\"FO.slide($i)\"><div class=\"tin").append(if (body.contains("pslide")) " ptin" else "").append("\">")
                .append(body).append("</div><span>").append(i + 1).append("</span></div>")
        }
        sb.append("</div>")
        bottomBar.visibility = View.GONE
        web?.loadDataWithBaseURL(null, Html.page(pal, sb.toString(), "slides"), "text/html", "utf-8", null)
    }

    private fun setPresenting(on: Boolean) {
        if (on == presenting) return
        presenting = on
        if (on) {
            slideGrid = false
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            setFullscreen(true)
            go(page)
        } else {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            setFullscreen(false)
            if (rendered?.deck != null) go(page) else applyPageState()
            if ((rendered?.pages?.size ?: 0) > 1) bottomBar.visibility = View.VISIBLE
        }
    }

    private fun showNotes() {
        val n = rendered?.notes?.getOrNull(page)?.takeIf { it.isNotBlank() }
        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.speaker_notes) + " · " + (page + 1))
            .setMessage(n ?: getString(R.string.no_notes)).setPositiveButton(R.string.ok, null).show()
    }

    private fun printDoc() {
        val pm = getSystemService(android.print.PrintManager::class.java) ?: return
        val name = item?.name ?: "document"
        if (pdf != null) {
            val u = uri ?: return
            pm.print(name, object : android.print.PrintDocumentAdapter() {
                override fun onLayout(o: android.print.PrintAttributes?, n: android.print.PrintAttributes, c: android.os.CancellationSignal?, cb: android.print.PrintDocumentAdapter.LayoutResultCallback, e: Bundle?) {
                    if (c?.isCanceled == true) { cb.onLayoutCancelled(); return }
                    cb.onLayoutFinished(android.print.PrintDocumentInfo.Builder(name).setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pdfCount).build(), true)
                }
                override fun onWrite(pages: Array<out android.print.PageRange>?, dest: ParcelFileDescriptor, c: android.os.CancellationSignal?, cb: android.print.PrintDocumentAdapter.WriteResultCallback) {
                    try {
                        open(u).use { i -> java.io.FileOutputStream(dest.fileDescriptor).use { i.copyTo(it) } }
                        cb.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                    } catch (t: Throwable) { cb.onWriteFailed(t.message) }
                }
            }, null)
        } else web?.let { pm.print(name, it.createPrintDocumentAdapter(name), null) }
    }

    /** PDF page grid, shown in place like the slide grid (no popup). Tap a page to open it; grid icon or back closes it. */
    private var pdfGrid: androidx.recyclerview.widget.RecyclerView? = null
    private val pdfThumbCache = android.util.LruCache<Int, Bitmap>(80)

    private fun showThumbnails() {
        if (pdfGrid != null) { closePdfGrid(); return }
        val r = pdf ?: return
        if (selectionMode != null) clearPdfSelection()
        val d = resources.displayMetrics.density
        val gap = (12 * d).toInt()
        val cols = (resources.displayMetrics.widthPixels / d / 170f).toInt().coerceAtLeast(2)
        val rv = androidx.recyclerview.widget.RecyclerView(this)
        rv.setBackgroundColor(color(R.color.appbase))
        rv.layoutManager = androidx.recyclerview.widget.GridLayoutManager(this, cols)
        rv.setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
        rv.clipToPadding = false
        val thumbW = ((resources.displayMetrics.widthPixels / cols) * 0.9f).toInt().coerceIn(160, 480)
        rv.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            override fun getItemCount() = pdfCount
            override fun onCreateViewHolder(p: ViewGroup, t: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                val card = LinearLayout(this@ViewerActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
                    clipToOutline = true
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(gap / 2, gap / 2, gap / 2, gap / 2) }
                }
                val iv = android.widget.ImageView(this@ViewerActivity).apply {
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true
                    setBackgroundColor(Color.WHITE); minimumHeight = (140 * d).toInt()
                }
                val tv = TextView(this@ViewerActivity).apply {
                    gravity = android.view.Gravity.CENTER; textSize = 22f; setTextColor(color(R.color.ink_muted))
                    setPadding(0, (6 * d).toInt(), 0, 0)
                }
                card.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)); card.addView(tv)
                return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(card) {}
            }
            override fun onBindViewHolder(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, pos: Int) {
                val card = h.itemView as LinearLayout
                val iv = card.getChildAt(0) as android.widget.ImageView
                (card.getChildAt(1) as TextView).text = (pos + 1).toString()
                card.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.WHITE); cornerRadius = 14 * d
                    setStroke((2.5f * d).toInt(), if (pos == page) color(R.color.green) else Color.TRANSPARENT)
                }
                card.setOnClickListener { closePdfGrid(); showPdfPage(pos) }
                iv.tag = pos
                val c = pdfThumbCache.get(pos)
                if (c != null && !c.isRecycled) { iv.setImageBitmap(c); return }
                iv.setImageDrawable(null)
                io.execute {
                    if (destroyed) return@execute
                    val bmp = runCatching {
                        synchronized(r) {
                            r.openPage(pos).use { p ->
                                val hgt = (thumbW.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                                Bitmap.createBitmap(thumbW, hgt, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(Color.WHITE); p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                            }
                        }
                    }.getOrNull() ?: return@execute
                    main.post { pdfThumbCache.put(pos, bmp); if (iv.tag == pos) iv.setImageBitmap(bmp) }
                }
            }
        }
        rv.scrollToPosition(page)
        content.addView(rv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pdfGrid = rv
        bottomBar.visibility = View.GONE
    }

    private fun closePdfGrid() {
        val g = pdfGrid ?: return
        content.removeView(g)
        pdfGrid = null
        if (pdf != null && !fullscreen) bottomBar.visibility = View.VISIBLE
    }

    override fun onCreate(s: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(s)
        // Opened by Settings › Set as default only to let the user pick "Always": confirm and close.
        if (intent.getBooleanExtra(DefaultAppsActivity.EXTRA_PROBE, false)) {
            android.widget.Toast.makeText(this, R.string.def_set_ok, android.widget.Toast.LENGTH_SHORT).show()
            finish(); return
        }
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
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (presenting) { setPresenting(false); return }
                if (pdfGrid != null) { closePdfGrid(); return }
                if (slideGrid) { toggleSlideGrid(); bottomBar.visibility = if ((rendered?.pages?.size ?: 0) > 1) View.VISIBLE else View.GONE; return }
                if (fullscreen) { setFullscreen(false); return }
                if (findBar.visibility == View.VISIBLE) { closeFind(); return }
                finish()
            }
        })
        start()
    }

    private fun addNotice(text: String) {
        notices += text
        findViewById<TextView>(R.id.notice).apply { this.text = notices.joinToString("\n"); visibility = View.VISIBLE }
    }

    private fun start() {
        val u = when {
            intent.getStringExtra(EXTRA_URI) != null -> Uri.parse(intent.getStringExtra(EXTRA_URI))
            intent.action == Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: intent.data
            intent.action == Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.also { if (it.size > 1) addNotice(getString(R.string.multi_note, it.size)) }?.firstOrNull()
            else -> intent.data
        }
        if (u == null) { fail(R.string.no_access); return }
        uri = u
        val known = intent.getStringExtra(EXTRA_NAME)
        bar.title.text = known ?: ""
        io.execute {
            // A recent/saved file that was deleted or lost its permission: say exactly that, keep its Recent entry as it was.
            if (u.scheme == "content" || u.scheme == "file") {
                val st = runCatching { Storage.check(this, FileItem(u.toString(), known ?: "", 0, 0, null)).state }.getOrDefault(FileState.OK)
                if (st != FileState.OK) {
                    main.post {
                        if (destroyed) return@post
                        bar.title.text = known ?: u.lastPathSegment?.substringAfterLast('/') ?: ""
                        missing = st
                        fail(if (st == FileState.NO_ACCESS) R.string.no_access else R.string.missing_file_exact)
                    }
                    return@execute
                }
            }
            val f = Storage.describe(this, u).let { d ->
                if (known != null) d.copy(name = known, mime = d.mime ?: intent.getStringExtra(EXTRA_MIME)) else d
            }.let { if (it.mime == null || it.mime == "application/octet-stream") it.copy(mime = intent.type?.takeIf { t -> t != "*/*" } ?: it.mime) else it }
            // Content-based detection: signature + container structure first, then extension, then MIME.
            val head = runCatching { open(u).use { s -> val b = ByteArray(64); var n = 0
                while (n < b.size) { val r = s.read(b, n, b.size - n); if (r <= 0) break; n += r }; b.copyOf(n) } }.getOrNull()
            val (detected, mismatch) = if (head == null) f.kind to false
                else runCatching { Detect.resolve(f.name, f.mime, head) { open(u) } }.getOrDefault(f.kind to false)
            main.post {
                if (destroyed) return@post
                item = f
                kind = detected
                bar.title.text = f.name
                bar.action(bar.a3, R.drawable.ic_more_vert, R.string.more) { showMore(it) }
                if (mismatch && detected != null) addNotice(getString(R.string.mismatch_note, detected.name))
                if (u.scheme == "content" || u.scheme == "file") Prefs.addRecent(f)
                load()
            }
        }
    }

    private fun load() {
        val k = kind ?: run { fail(R.string.not_supported); return }
        val u = uri ?: return
        progress.visibility = View.VISIBLE
        if (k == Kind.APK) {
            // Opening an .apk starts the install right away; the package details stay behind it.
            bar.action(bar.a1, R.drawable.ic_install, R.string.install) { startApkInstall() }
            startApkInstall()
        }
        when (k) {
            Kind.BITMAP, Kind.GIF -> loadImage(u, k)
            Kind.PDF -> loadPdf(u)
            else -> io.execute {
                val r = try { convert(u, k) } catch (t: Throwable) { main.post { failFor(t) }; return@execute }
                main.post { if (!destroyed) show(r) }
            }
        }
    }

    /** Set while waiting for the user to allow "Install unknown apps"; install resumes in onResume. */
    private var installPending = false

    private fun startApkInstall() {
        val u = uri ?: return
        if (!ApkInstaller.ensureAllowed(this)) { installPending = true; return }
        installPending = false
        ApkInstaller.install(this, u)
    }

    override fun onResume() {
        super.onResume()
        if (installPending && (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls())) startApkInstall()
        else installPending = false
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
            Kind.ZIP -> Archive.zip(open(u), pal)
            Kind.CBZ -> Archive.cbz(open(u), pal)
            Kind.EPUB -> Archive.epub(open(u).use { Office.readZip(it) }, pal)
            Kind.APK -> Archive.apk(this, open(u), pal)
            Kind.HTML -> { val (b, t) = readBytes(u, Office.MAX_TEXT); Rendered(listOf(decodeText(b)), notice = if (t) R.string.too_large else null) }
            Kind.SVG -> {
                val (b, _) = readBytes(u, 8 * 1024 * 1024)
                val svg = decodeText(b).replaceFirst(Regex("<\\?xml[^>]*>"), "")
                Rendered(listOf("<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>html,body{margin:0;height:100%;background:${pal.base}}body{display:flex;align-items:center;justify-content:center}svg{max-width:100%;max-height:100vh;height:auto;background:#fff}</style></head><body>$svg</body></html>"))
            }
            else -> { val (b, t) = readBytes(u, Office.MAX_TEXT); Office.text(decodeText(b), k, pal, t, name) }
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
            javaScriptEnabled = jsAllowed
            textZoom = Prefs.textZoom
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = false // online images, fonts and styles in HTML / Markdown / docs load when there is internet
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            domStorageEnabled = jsAllowed
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            loadWithOverviewMode = false
            useWideViewPort = true
        }
        w.isVerticalScrollBarEnabled = true
        if (jsAllowed) w.addJavascriptInterface(Bridge(), "FO")
        w.webViewClient = object : android.webkit.WebViewClient() {
            // Links: in-page anchors scroll; web, mail, phone and map links open in the right app.
            override fun shouldOverrideUrlLoading(v: WebView, req: android.webkit.WebResourceRequest): Boolean {
                val u = req.url
                if (u.fragment != null && (u.scheme == null || u.scheme == "about" || u.scheme == "data")) return false
                openLink(u); return true
            }
            override fun onPageFinished(v: WebView, url: String?) {
                if (!slideGrid) applyPageState()
                if (deckLoaded && pendingScroll >= 0) { val k = pendingScroll; pendingScroll = -1; scrollDeck(k, false) }
            }
        }
        w.setFindListener { active, total, done -> if (done) findCount.text = if (total == 0) getString(R.string.no_matches) else "${active + 1}/$total" }
        content.addView(w, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        return w
    }

    private fun show(r: Rendered) {
        progress.visibility = View.GONE
        rendered = r
        r.notice?.let { addNotice(getString(it)) }
        webView()
        setupToolbar()
        when (r.mode) {
            Rendered.Mode.PAGED -> if (r.pages.size > 1) bottomBar.visibility = View.VISIBLE
            Rendered.Mode.TABS -> if (r.pages.size > 1) buildTabs(r.labels)
            else -> {}
        }
        val start = if (Prefs.rememberPosition && r.pages.size > 1) Prefs.position(uri.toString()).coerceIn(0, r.pages.size - 1) else 0
        go(start)
    }

    private fun buildTabs(labels: List<String>) {
        findViewById<View>(R.id.tabsScroll).visibility = View.VISIBLE
        val tabs = findViewById<LinearLayout>(R.id.tabs)
        val d = resources.displayMetrics.density
        labels.forEachIndexed { i, l ->
            val t = TextView(this).apply {
                text = l; textSize = 13f; setTextColor(color(R.color.ink)); setBackgroundResource(R.drawable.bg_chip)
                typeface = androidx.core.content.res.ResourcesCompat.getFont(this@ViewerActivity, R.font.bvp_semibold)
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0); gravity = android.view.Gravity.CENTER
                maxLines = 1; isClickable = true; setOnClickListener { go(i) }
            }
            tabs.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (36 * d).toInt()).apply { marginStart = (4 * d).toInt(); marginEnd = (4 * d).toInt() })
        }
    }

    /** Left/right slide when the page changes (next slides in from the right, previous from the left). */
    private fun slideIn(v: View, dir: Int) {
        if (dir == 0 || v.width == 0) return
        v.animate().cancel()
        v.translationX = dir * v.width * 0.9f
        v.alpha = 0.5f
        v.animate().translationX(0f).alpha(1f).setDuration(200)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
    }

    private fun go(i: Int) {
        if (pdf != null) { showPdfPage(i); return }
        val r = rendered ?: return
        if (i !in r.pages.indices) return
        val dir = if (i > page) 1 else if (i < page) -1 else 0
        if (r.deck != null && !presenting) {
            page = i
            slideGrid = false
            web?.clearMatches()
            if (findBar.visibility == View.VISIBLE) findCount.text = ""
            if (deckLoaded) scrollDeck(i, true)
            else { deckLoaded = true; pendingScroll = i; web?.loadDataWithBaseURL(null, r.deck, "text/html", "utf-8", null) }
            pageUi(i)
            return
        }
        deckLoaded = false
        page = i
        slideGrid = false
        if (vmode == VMode.SHEET) findViewById<View>(R.id.cellBar).visibility = View.GONE
        web?.clearMatches()
        if (findBar.visibility == View.VISIBLE) findCount.text = ""
        web?.loadDataWithBaseURL(null, r.pages[i], "text/html", "utf-8", null)
        web?.let { slideIn(it, dir) }
        pageUi(i)
    }

    private fun scrollDeck(i: Int, smooth: Boolean) {
        js("(function(){var e=document.getElementById('s$i'); if(e) e.scrollIntoView({behavior:'${if (smooth) "smooth" else "auto"}',block:'start'});})()")
    }

    private fun pageUi(i: Int) {
        val r = rendered ?: return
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
    private fun makeRenderer(fd: ParcelFileDescriptor, pw: String?): PdfRenderer =
        if (pw != null && Build.VERSION.SDK_INT >= 35) PdfRenderer(fd, android.graphics.pdf.LoadParams.Builder().setPassword(pw).build()) else PdfRenderer(fd)

    private fun loadPdf(u: Uri, password: String? = null) {
        progress.visibility = View.VISIBLE
        io.execute {
            try {
                val direct = try { contentResolver.openFileDescriptor(u, "r") }
                    catch (e: FileNotFoundException) { throw e } catch (e: SecurityException) { throw e } catch (e: Exception) { null }
                var fd: ParcelFileDescriptor
                var r: PdfRenderer? = null
                if (direct != null) {
                    fd = direct
                    try { r = makeRenderer(fd, password) }
                    catch (e: SecurityException) { runCatching { fd.close() }; throw PasswordNeeded() }
                    catch (e: Exception) { runCatching { fd.close() } } // not seekable: copy below
                }
                if (r == null) {
                    val tmp = File(cacheDir, "view.pdf")
                    open(u).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    fd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                    try { r = makeRenderer(fd, password) } catch (e: SecurityException) { runCatching { fd.close() }; throw PasswordNeeded() }
                } else fd = direct!!
                pfd = fd; pdf = r; pdfCount = r.pageCount
                main.post {
                    if (destroyed) return@post
                    progress.visibility = View.GONE
                    findViewById<View>(R.id.error).visibility = View.GONE
                    if (pdfCount == 0) { fail(R.string.empty_doc); return@post }
                    val v = imageView()
                    v.setBackgroundColor(color(R.color.appbase))
                    v.onSwipe = { dir -> go(page + dir) }
                    v.canSwipe = { dir -> (page + dir) in 0 until pdfCount }
                    if (pdfTextSupported()) {
                        v.onTapAt = { x, y -> pdfTap(x, y) }
                        v.onLongPressAt = { x, y -> pdfLongPress(x, y) }
                    }
                    bottomBar.visibility = View.VISIBLE
                    bar.action(bar.a1, R.drawable.ic_grid_view, R.string.thumbnails) { showThumbnails() }
                    if (pdfTextSupported()) bar.action(bar.a2, R.drawable.ic_search, R.string.find) { openFind() }
                    val start = if (Prefs.rememberPosition) Prefs.position(u.toString()).coerceIn(0, pdfCount - 1) else 0
                    content.post { showPdfPage(start) }
                }
            } catch (p: PasswordNeeded) {
                main.post { if (!destroyed) askPassword(u, password != null) }
            } catch (t: Throwable) {
                main.post { failFor(t) }
            }
        }
    }

    private fun askPassword(u: Uri, wrong: Boolean) {
        progress.visibility = View.GONE
        if (Build.VERSION.SDK_INT < 35) { fail(R.string.pdf_locked_old); return }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.password)
        }
        val d = resources.displayMetrics.density
        val wrap = FrameLayout(this).apply { setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0); addView(input) }
        MaterialAlertDialogBuilder(this).setTitle(R.string.pdf_locked)
            .setMessage(if (wrong) R.string.wrong_password else R.string.enter_password)
            .setView(wrap).setCancelable(false)
            .setPositiveButton(R.string.open) { _, _ -> loadPdf(u, input.text.toString()) }
            .setNegativeButton(R.string.cancel) { _, _ -> fail(R.string.pdf_locked_sub) }
            .show()
    }

    // ---------- PDF links and text selection ----------
    private class PdfLinks(val urls: List<Pair<List<RectF>, Uri>>, val gotos: List<Pair<List<RectF>, Int>>, val texts: List<Pair<List<RectF>, String>>)
    private val pdfInfo = java.util.concurrent.ConcurrentHashMap<Int, PdfLinks>()
    private var selectionMode: android.view.ActionMode? = null
    private var selectedText = ""

    /** Reads links and text blocks of a page once (worker thread), in page points. */
    @SuppressLint("NewApi")
    private fun pdfInfoFor(i: Int): PdfLinks? {
        pdfInfo[i]?.let { return it }
        val r = pdf ?: return null
        return try {
            synchronized(r) {
                r.openPage(i).use { p ->
                    val raw = p.textContents
                    // Android's PdfRenderer returns the page text as ONE PdfPageTextContent built without
                    // bounds (getBounds() is empty), so every block was filtered out and long-press said
                    // "No text here" even though the text is there. Rebuild per-line boxes with searchText().
                    val withBounds = raw.filter { it.bounds.isNotEmpty() && it.text.isNotBlank() }.map { t -> t.bounds to t.text }
                    PdfLinks(
                        p.linkContents.mapNotNull { l -> l.uri?.let { u -> l.bounds to u } },
                        p.gotoLinks.map { g -> g.bounds to g.destination.pageNumber },
                        withBounds.ifEmpty { pdfLineBlocks(p, raw.joinToString("\n") { it.text }) }
                    )
                }
            }.also { pdfInfo[i] = it }
        } catch (_: Throwable) { null }
    }

    /** Line-level text blocks with real page boxes, found by searching each line (and word, as a fallback) of the page text. */
    @SuppressLint("NewApi")
    private fun pdfLineBlocks(p: PdfRenderer.Page, full: String): List<Pair<List<RectF>, String>> {
        if (full.isBlank()) return emptyList()
        val wordHits = HashMap<String, List<android.graphics.pdf.models.PageMatchBounds>>()
        fun search(q: String) = runCatching { p.searchText(q) }.getOrNull().orEmpty()
        fun nearest(hits: List<android.graphics.pdf.models.PageMatchBounds>, at: Int) =
            hits.filter { it.bounds.isNotEmpty() }.minByOrNull { kotlin.math.abs(it.textStartIndex - at) }
        val out = ArrayList<Pair<List<RectF>, String>>()
        Regex("[^\\r\\n]+").findAll(full).forEach { m ->
            val line = m.value.trim()
            if (line.isEmpty()) return@forEach
            val at = m.range.first + m.value.indexOf(line)
            val whole = nearest(search(line), at)
            if (whole != null) { out += whole.bounds to line; return@forEach }
            // Line didn't match as a whole (odd spacing, ligatures): collect its words instead.
            val rects = ArrayList<RectF>()
            Regex("\\S+").findAll(line).forEach { w ->
                val hits = wordHits.getOrPut(w.value.lowercase()) { search(w.value) }
                nearest(hits, at + w.range.first)?.let { rects += it.bounds }
            }
            if (rects.isNotEmpty()) out += rects to line
        }
        return out
    }

    private fun hit(rects: List<RectF>, x: Float, y: Float, pad: Float = 0f) = rects.any { r ->
        x >= r.left * pdfScale - pad && x <= r.right * pdfScale + pad && y >= r.top * pdfScale - pad && y <= r.bottom * pdfScale + pad }

    private fun pdfTap(x: Float, y: Float): Boolean {
        if (selectionMode != null) { clearPdfSelection(); return true }
        val info = pdfInfo[page] ?: run { pdfIo.execute { pdfInfoFor(page) }; return false }
        val pad = 6 * resources.displayMetrics.density
        info.urls.firstOrNull { hit(it.first, x, y, pad) }?.let { openLink(it.second); return true }
        info.gotos.firstOrNull { hit(it.first, x, y, pad) }?.let { go(it.second.coerceIn(0, pdfCount - 1)); return true }
        return false
    }

    private fun pdfLongPress(x: Float, y: Float) {
        val i = page
        pdfIo.execute {
            val info = pdfInfoFor(i) ?: return@execute
            main.post {
                if (destroyed || page != i) return@post
                // Blocks without bounds or text can't be selected (some PDFs report empty ones).
                val texts = info.texts.filter { it.first.isNotEmpty() && it.second.isNotBlank() }
                val block = texts.firstOrNull { hit(it.first, x, y, 4 * resources.displayMetrics.density) }
                    ?: texts.minByOrNull { b -> b.first.minOfOrNull { r -> kotlin.math.abs((r.centerY() * pdfScale) - y) + kotlin.math.abs((r.centerX() * pdfScale) - x) / 4 } ?: Float.MAX_VALUE }
                if (block == null || block.second.isBlank()) { toast(R.string.no_text); return@post }
                // Narrow to the line under the finger when the block spans many lines.
                val line = block.first.firstOrNull { hit(listOf(it), x, y, 4 * resources.displayMetrics.density) }
                selectPdf(block.first, block.second, line)
            }
        }
    }

    private fun selectPdf(rects: List<RectF>, text: String, focus: RectF?) {
        val v = image ?: return
        selectedText = text
        v.selection = rects.map { RectF(it.left * pdfScale, it.top * pdfScale, it.right * pdfScale, it.bottom * pdfScale) }
        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val area = (focus ?: rects.firstOrNull() ?: return).let { RectF(it.left * pdfScale, it.top * pdfScale, it.right * pdfScale, it.bottom * pdfScale) }
        selectionMode?.finish()
        selectionMode = v.startActionMode(object : android.view.ActionMode.Callback2() {
            override fun onCreateActionMode(m: android.view.ActionMode, menu: android.view.Menu): Boolean {
                menu.add(0, 1, 0, R.string.copy); menu.add(0, 2, 1, R.string.select_all)
                menu.add(0, 3, 2, R.string.share); menu.add(0, 4, 3, R.string.web_search)
                return true
            }
            override fun onPrepareActionMode(m: android.view.ActionMode, menu: android.view.Menu) = false
            override fun onActionItemClicked(m: android.view.ActionMode, item: android.view.MenuItem): Boolean {
                when (item.itemId) {
                    1 -> { getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("text", selectedText)); toast(R.string.copied); m.finish() }
                    2 -> { val info = pdfInfo[page] ?: return true
                        selectedText = info.texts.joinToString("\n") { it.second }
                        v.selection = info.texts.flatMap { it.first }.map { RectF(it.left * pdfScale, it.top * pdfScale, it.right * pdfScale, it.bottom * pdfScale) }
                        m.invalidateContentRect() }
                    3 -> { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, selectedText), null)); m.finish() }
                    4 -> { runCatching { startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, selectedText.take(400))) }
                            .onFailure { openLink(Uri.parse("https://www.google.com/search?q=" + Uri.encode(selectedText.take(400)))) }; m.finish() }
                }
                return true
            }
            override fun onDestroyActionMode(m: android.view.ActionMode) { selectionMode = null; v.selection = emptyList() }
            override fun onGetContentRect(m: android.view.ActionMode, view: View, out: android.graphics.Rect) {
                v.toScreen(area).roundOut(out)
            }
        }, android.view.ActionMode.TYPE_FLOATING)
    }

    private fun clearPdfSelection() { selectionMode?.finish(); image?.selection = emptyList() }

    /** Opens a web, mail, phone or other link in the app that handles it. */
    private fun openLink(u: Uri) {
        val scheme = u.scheme?.lowercase() ?: return
        if (scheme == "javascript" || scheme == "file" || scheme == "content") return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE)) }
            .onFailure { toast(R.string.no_app) }
    }

    private fun toast(id: Int) = android.widget.Toast.makeText(this, id, android.widget.Toast.LENGTH_SHORT).show()

    private fun pdfTextSupported(): Boolean =
        Build.VERSION.SDK_INT >= 35 || (Build.VERSION.SDK_INT >= 30 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13)

    private fun showPdfPage(i: Int) {
        if (i !in 0 until pdfCount) return
        if (pdfGrid != null) closePdfGrid()
        val dir = if (i > page) 1 else if (i < page) -1 else 0
        page = i
        pageLabel.text = "${i + 1} / $pdfCount"
        findViewById<View>(R.id.btnPrev).isEnabled = i > 0
        findViewById<View>(R.id.btnNext).isEnabled = i < pdfCount - 1
        if (pdfTargetW == 0) pdfTargetW = min(1800, (content.width.coerceAtLeast(720) * 3 / 2))
        val cached = pdfCache.get(i)
        if (cached != null && !cached.isRecycled) { displayPdf(cached, dir); prefetchPdf(i); return }
        pdfIo.execute {
            val bmp = renderPdfPage(i)
            main.post {
                if (destroyed) return@post
                if (bmp != null && page == i) displayPdf(bmp, dir)
                prefetchPdf(i)
            }
        }
    }

    /** Renders one page (worker thread). Results go into the cache. */
    private fun renderPdfPage(i: Int): Bitmap? {
        pdfCache.get(i)?.let { if (!it.isRecycled) return it }
        val r = pdf ?: return null
        return try {
            synchronized(r) {
                r.openPage(i).use { p ->
                    var scale = pdfTargetW.toFloat() / p.width
                    if (p.width * scale * p.height * scale > 6_000_000) scale = kotlin.math.sqrt(6_000_000f / (p.width * p.height))
                    val b = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    pdfScale = scale
                    b
                }
            }.also { pdfCache.put(i, it) }
        } catch (t: Throwable) { null }
    }

    /** Pre-renders the next and previous pages in the background. */
    private fun prefetchPdf(i: Int) {
        for (k in intArrayOf(i + 1, i - 1, i + 2)) {
            if (k !in 0 until pdfCount || pdfCache.get(k) != null || !pdfPending.add(k)) continue
            pdfIo.execute { try { if (!destroyed && kotlin.math.abs(k - page) <= 2) renderPdfPage(k) } finally { pdfPending.remove(k) } }
        }
    }

    private fun displayPdf(bmp: Bitmap, dir: Int) {
        if (selectionMode != null) clearPdfSelection()
        if (pdfTextSupported()) { val i = page; pdfIo.execute { pdfInfoFor(i) } }
        val v = imageView()
        v.setImageBitmap(bmp)
        pdfBitmap = bmp
        applyHighlights()
        slideIn(v, dir)
    }

    private fun applyHighlights() {
        val m = matches.getOrNull(matchIdx)
        image?.highlights = if (m != null && m.first == page) m.second.map { RectF(it.left * pdfScale, it.top * pdfScale, it.right * pdfScale, it.bottom * pdfScale) } else emptyList()
    }

    @SuppressLint("NewApi")
    private fun pdfSearch(q: String) {
        val r = pdf ?: return
        val t = ++findToken
        if (matches.isEmpty()) findCount.text = "…"
        pdfIo.execute {
            if (t != findToken) return@execute
            val found = ArrayList<Pair<Int, List<RectF>>>()
            try {
                // Current page first so the first hit shows instantly, then the rest.
                val order = (page until pdfCount) + (0 until page)
                for (i in order) {
                    if (t != findToken) return@execute
                    synchronized(r) { r.openPage(i).use { p -> p.searchText(q).forEach { found += i to it.bounds } } }
                }
            } catch (_: Throwable) { }
            found.sortBy { it.first }
            main.post {
                if (t != findToken || destroyed) return@post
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
            if (a == EditorInfo.IME_ACTION_SEARCH || e?.keyCode == KeyEvent.KEYCODE_ENTER) { step(true); true } else false
        }
        // Search as you type: every character updates the matches, no need to press Search.
        findText.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (findBar.visibility != View.VISIBLE) return
                val q = s?.toString()?.trim().orEmpty()
                if (q.isEmpty()) {
                    findToken++
                    web?.clearMatches(); findCount.text = ""
                    matches = emptyList(); matchIdx = -1; applyHighlights()
                } else runFind(hideKeyboard = false)
            }
        })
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

    private fun runFind(hideKeyboard: Boolean = false) {
        val q = findText.text.toString().trim()
        if (q.isEmpty()) return
        if (hideKeyboard) getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(findText.windowToken, 0)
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

    private fun showMore(anchor: View) {
        val f = item ?: return
        val m = android.widget.PopupMenu(this, anchor)
        val menu = m.menu
        var order = 0
        fun add(id: Int, title: Int, checked: Boolean? = null) {
            val it = menu.add(0, id, order++, title)
            if (checked != null) { it.isCheckable = true; it.isChecked = checked }
        }
        val rendered = rendered
        val isWeb = rendered != null && pdf == null
        when {
            pdf != null -> {
                add(10, R.string.thumbnails)
                add(11, R.string.go_to_page)
                if (pdfTextSupported()) add(12, R.string.page_text)
            }
            vmode == VMode.DOC && isWeb -> {
                add(20, R.string.print_layout, printLayout)
                if (isNight()) add(21, R.string.light_page, lightPage)
                add(22, R.string.outline)
                add(23, R.string.word_count)
                add(24, R.string.text_size)
                if ((rendered?.pages?.size ?: 0) > 1) add(11, R.string.go_to_page)
            }
            vmode == VMode.SHEET && isWeb -> {
                add(30, R.string.gridlines, gridlines)
                add(31, R.string.go_to_cell)
                add(32, R.string.zoom_in); add(33, R.string.zoom_out)
            }
            vmode == VMode.SLIDE && isWeb -> {
                add(40, R.string.present)
                add(41, R.string.slide_grid)
                add(42, R.string.speaker_notes)
                add(43, R.string.find)
                if (isNight()) add(21, R.string.light_page, lightPage)
                add(11, R.string.go_to_page)
            }
            vmode == VMode.CODE && isWeb -> {
                add(50, R.string.word_wrap, Prefs.wrapText)
                add(51, R.string.line_numbers, Prefs.lineNumbers)
                add(23, R.string.word_count)
                add(24, R.string.text_size)
            }
        }
        add(1, R.string.share)
        if (pdf != null || isWeb) add(5, R.string.print)
        add(2, R.string.info)
        if (kind != null) add(3, R.string.full_screen)
        add(4, R.string.open_with)
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> shareFile(this, f)
                2 -> showFileInfo(this, f)
                3 -> setFullscreen(true)
                4 -> openWith()
                5 -> printDoc()
                10 -> showThumbnails()
                11 -> askPage()
                12 -> showPageText()
                20 -> { printLayout = !printLayout; applyPageState() }
                21 -> { lightPage = !lightPage; applyPageState() }
                22 -> showOutline()
                23 -> showWordCount()
                24 -> askTextSize()
                30 -> { gridlines = !gridlines; applyPageState() }
                31 -> askCell()
                32 -> web?.zoomIn()
                33 -> web?.zoomOut()
                40 -> setPresenting(true)
                41 -> toggleSlideGrid()
                42 -> showNotes()
                43 -> openFind()
                50 -> { Prefs.wrapText = !Prefs.wrapText; reconvert() }
                51 -> { Prefs.lineNumbers = !Prefs.lineNumbers; reconvert() }
            }
            true
        }
        m.show()
    }

    private fun isNight() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Re-renders a text file after a view option changed. */
    private fun reconvert() {
        val u = uri ?: return; val k = kind ?: return
        val keep = page
        io.execute {
            val r = runCatching { convert(u, k) }.getOrNull() ?: return@execute
            main.post { if (!destroyed) { rendered = r; deckLoaded = false; go(keep.coerceIn(0, r.pages.size - 1)) } }
        }
    }

    private fun setFullscreen(on: Boolean) {
        if (on == fullscreen) return
        fullscreen = on
        val views = listOf(findViewById<View>(R.id.topbar), bottomBar, findViewById<View>(R.id.tabsScroll))
        val ctl = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            views.forEachIndexed { i, v -> savedVis[i] = v.visibility; v.visibility = View.GONE }
            findViewById<View>(R.id.notice).visibility = View.GONE
            ctl.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            android.widget.Toast.makeText(this, R.string.exit_full_screen, android.widget.Toast.LENGTH_SHORT).show()
        } else {
            views.forEachIndexed { i, v -> v.visibility = savedVis[i] }
            if (notices.isNotEmpty()) findViewById<View>(R.id.notice).visibility = View.VISIBLE
            ctl.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun failFor(t: Throwable) {
        if (destroyed) return
        fail(when (t) {
            is SecurityException -> R.string.no_access
            is FileNotFoundException -> R.string.missing_file_exact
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
        val btn = findViewById<com.google.android.material.button.MaterialButton>(R.id.openWith)
        if (missing != FileState.OK && uri != null && Prefs.recents().any { it.uri == uri.toString() }) {
            // another app can't open a file that is gone either: offer to clean up Recent instead
            btn.visibility = View.VISIBLE
            btn.setText(R.string.remove_recent)
            btn.setOnClickListener { Prefs.removeRecent(uri.toString()); finish() }
        } else btn.visibility = if (uri != null && msg != R.string.no_access && missing == FileState.OK) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.errorTitle)?.setText(when (missing) {
            FileState.DELETED -> R.string.deleted_title
            FileState.NO_ACCESS -> R.string.no_access_title
            FileState.OK -> R.string.cant_open
        })
        bar.a1.visibility = View.GONE; bar.a2.visibility = View.GONE
        findViewById<View>(R.id.tabsScroll).visibility = View.GONE
    }

    private fun openWith() {
        val u = uri ?: return
        val out = item?.let { shareableUri(this, it) } ?: u
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(out, item?.mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(i, getString(R.string.open_with))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ViewerActivity::class.java)))
        runCatching { startActivity(chooser) }
    }

    override fun onPause() {
        super.onPause()
        val u = uri ?: return
        val multi = pdf != null || (rendered?.pages?.size ?: 0) > 1
        if (Prefs.rememberPosition && multi) Prefs.savePosition(u.toString(), page)
    }

    override fun onDestroy() {
        destroyed = true
        findToken++
        pdfIo.shutdownNow()
        super.onDestroy()
        web?.destroy()
        io.execute {
            runCatching { pdf?.let { synchronized(it) { it.close() } } }
            runCatching { pfd?.close() }
        }
        io.shutdown()
    }
}
