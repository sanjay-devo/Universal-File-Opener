package com.fileopener.icc

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * Browse tab. Opens like a phone's file manager: every file on the device, newest first,
 * grouped by day (Today | 25 items) with collapsible sections. The folder button in the
 * top bar switches to folder browsing (internal storage and added folders).
 */
class FilesFragment : Fragment() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val stack = ArrayList<FileItem>()
    private var foldersMode = false
    private lateinit var bar: TopBar
    private lateinit var listView: RecyclerView
    private lateinit var adapter: FileAdapter
    private lateinit var allAdapter: AllFilesAdapter
    private lateinit var empty: View
    private lateinit var progress: View
    private lateinit var refresh: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private var raw: List<FileItem> = emptyList()
    private var token = 0
    private val listener: () -> Unit = { if (isAdded && !foldersMode) reload() }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View = i.inflate(R.layout.screen_list, c, false)

    override fun onViewCreated(v: View, s: Bundle?) {
        bar = TopBar(v)
        bar.back.setOnClickListener { goUp() }
        bar.action(bar.a1, R.drawable.ic_sort, R.string.sort) { anchor ->
            if (foldersMode) showSortMenu(anchor) { show(raw) }
            else showSortMenu(anchor, Prefs.allSort, { Prefs.allSort = it }) { showAll(Storage.index) }
        }
        bar.action(bar.a2, R.drawable.ic_folder, R.string.folders_view) { foldersMode = true; stack.clear(); reload() }
        bar.action(bar.a3, R.drawable.ic_settings, R.string.settings) { (activity as MainActivity).openSettings() }
        empty = v.findViewById(R.id.empty)
        progress = v.findViewById(R.id.progress)
        val open: (FileItem) -> Unit = { f -> if (f.isDir) { stack += f; reload() } else openViewer(requireContext(), f) }
        adapter = FileAdapter(open, R.drawable.ic_more_vert) { anchor, f -> showFileMenu(anchor, f, null) }
        allAdapter = AllFilesAdapter(open) { anchor, f -> showFileMenu(anchor, f, null) }
        refresh = v.findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.refresh).apply {
            isEnabled = true
            setColorSchemeColors(requireContext().color(R.color.green))
            setProgressBackgroundColorSchemeColor(requireContext().color(R.color.canvas))
            // Pull down: folders reload; all-files list does a full rescan (live updates handle the rest).
            setOnRefreshListener {
                if (foldersMode) reload()
                else { val c = requireContext(); if (Perms.has(c) || Storage.folders(c).isNotEmpty()) Storage.rescan(c) else isRefreshing = false }
            }
        }
        listView = v.findViewById<RecyclerView>(R.id.list).apply { layoutManager = LinearLayoutManager(context) }
        v.findViewById<MaterialButton>(R.id.emptyAction).setOnClickListener {
            val m = activity as MainActivity
            if (!Perms.has(m)) m.askPermission() else m.pickFolder()
        }
        reload()
    }

    override fun onStart() { super.onStart(); Storage.addListener(listener); Storage.quickRefresh(requireContext()) }
    override fun onHiddenChanged(hidden: Boolean) { if (!hidden) { Storage.quickRefresh(requireContext()); if (!foldersMode) reload() } }
    override fun onStop() { super.onStop(); Storage.removeListener(listener) }

    fun toRoot() { if (stack.isNotEmpty() || foldersMode) { stack.clear(); foldersMode = false; reload() } }

    fun goUp(): Boolean {
        if (stack.isNotEmpty()) { stack.removeAt(stack.size - 1); reload(); return true }
        if (foldersMode) { foldersMode = false; reload(); return true }
        return false
    }

    fun reload() {
        if (!isAdded) return
        val cur = stack.lastOrNull()
        val sub = foldersMode || cur != null
        bar.title.text = cur?.name ?: getString(if (foldersMode) R.string.folders_view else R.string.browse)
        bar.back.visibility = if (sub) View.VISIBLE else View.GONE
        bar.title.setPaddingRelative(if (sub) 4 else (12 * resources.displayMetrics.density).toInt(), 0, 0, 0)
        bar.a2.visibility = if (foldersMode) View.GONE else View.VISIBLE
        if (!foldersMode) {
            ++token
            if (listView.adapter !== allAdapter) listView.adapter = allAdapter
            showAll(Storage.index)
            return
        }
        if (listView.adapter !== adapter) listView.adapter = adapter
        val ctx = requireContext().applicationContext
        val t = ++token
        progress.visibility = View.VISIBLE
        io.execute {
            val list = runCatching {
                if (cur == null) Storage.roots(ctx)
                else Storage.children(ctx, Uri.parse(cur.uri))
            }.getOrDefault(emptyList())
            main.post { if (t == token && isAdded) { progress.visibility = View.GONE; refresh.isRefreshing = false; raw = list; show(list) } }
        }
    }

    private fun showAll(index: List<FileItem>) {
        if (!isAdded) return
        val perm = Perms.has(requireContext())
        val scanning = Storage.scanning
        progress.visibility = if (scanning && !refresh.isRefreshing) View.VISIBLE else View.GONE
        if (!scanning) refresh.isRefreshing = false
        val sort = Prefs.allSort
        val sorted = Storage.sorted(index, sort)
        allAdapter.setData(sorted, grouped = sort == 1 || sort == 4)
        val none = sorted.isEmpty()
        empty.visibility = if (none) View.VISIBLE else View.GONE
        if (none) {
            val v = requireView()
            v.findViewById<TextView>(R.id.emptyTitle).setText(when {
                !perm && Storage.folders(requireContext()).isEmpty() -> R.string.perm_title
                scanning -> R.string.scanning_files
                else -> R.string.no_files
            })
            v.findViewById<TextView>(R.id.emptySub).apply { setText(R.string.perm_short); visibility = if (!perm) View.VISIBLE else View.GONE }
            v.findViewById<MaterialButton>(R.id.emptyAction).apply { setText(R.string.allow_access); visibility = if (!perm) View.VISIBLE else View.GONE }
        }
    }

    private fun show(list: List<FileItem>) {
        adapter.items = if (stack.isEmpty()) list else Storage.sorted(list)
        val root = stack.isEmpty()
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        val v = requireView()
        val perm = Perms.has(requireContext())
        v.findViewById<TextView>(R.id.emptyTitle).setText(if (root) (if (perm) R.string.no_folders else R.string.perm_title) else R.string.empty_folder)
        v.findViewById<TextView>(R.id.emptySub).apply { setText(if (perm) R.string.no_folders_sub else R.string.perm_short); visibility = if (root) View.VISIBLE else View.GONE }
        v.findViewById<MaterialButton>(R.id.emptyAction).apply { setText(if (perm) R.string.add_folder else R.string.allow_access); visibility = if (root) View.VISIBLE else View.GONE }
    }
}

/** All files with day headers (Today | N items) that collapse on tap, like a file manager's Recent list. */
class AllFilesAdapter(
    private val onClick: (FileItem) -> Unit,
    private val onMore: (View, FileItem) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private class Section(val label: String, val files: List<FileItem>)
    private var sections: List<Section> = emptyList()
    private var flat: List<FileItem> = emptyList()
    private var grouped = true
    private val collapsed = HashSet<String>()
    private var rows: List<Any> = emptyList()

    fun setData(files: List<FileItem>, grouped: Boolean) {
        this.grouped = grouped
        flat = files
        sections = if (grouped) group(files) else emptyList()
        rebuild()
    }

    private fun group(files: List<FileItem>): List<Section> {
        val out = LinkedHashMap<String, MutableList<FileItem>>()
        val cal = Calendar.getInstance()
        for (f in files) {
            val key = dayLabel(f.modified, cal)
            out.getOrPut(key) { ArrayList() } += f
        }
        return out.map { Section(it.key, it.value) }
    }

    private var ctxToday: String = "Today"
    private var ctxYesterday: String = "Yesterday"
    private var ctxInternal: String = "Internal storage"

    private fun dayLabel(t: Long, cal: Calendar): String {
        if (t <= 0) return "—"
        if (DateUtils.isToday(t)) return ctxToday
        if (DateUtils.isToday(t + DateUtils.DAY_IN_MILLIS)) return ctxYesterday
        cal.timeInMillis = t
        val sameYear = cal.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR)
        return android.text.format.DateFormat.format(if (sameYear) "d MMM" else "d MMM yyyy", cal).toString()
    }

    private fun rebuild() {
        rows = if (!grouped) flat else buildList {
            for (s in sections) {
                add(s)
                if (s.label !in collapsed) addAll(s.files)
            }
        }
        notifyDataSetChanged()
    }

    override fun onAttachedToRecyclerView(rv: RecyclerView) {
        ctxToday = rv.context.getString(R.string.today)
        ctxYesterday = rv.context.getString(R.string.yesterday)
        ctxInternal = rv.context.getString(R.string.internal_storage)
    }

    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) = if (rows[position] is Section) 1 else 0

    private class Header(v: View, val text: TextView, val arrow: ImageView) : RecyclerView.ViewHolder(v)
    private class Row(v: View) : RecyclerView.ViewHolder(v)

    override fun onCreateViewHolder(p: ViewGroup, type: Int): RecyclerView.ViewHolder {
        val c = p.context
        if (type == 0) return Row(LayoutInflater.from(c).inflate(R.layout.item_file, p, false))
        val d = c.resources.displayMetrics.density
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (48 * d).toInt())
            setPadding((16 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), 0)
            val tv = android.util.TypedValue()
            c.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
        }
        val t = TextView(c, null, 0, R.style.Small).apply {
            textSize = 13f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.bvp_semibold)
        }
        box.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val a = ImageView(c).apply {
            setImageResource(R.drawable.ic_expand_more)
            imageTintList = android.content.res.ColorStateList.valueOf(c.color(R.color.ink_muted))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(a, LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt()))
        return Header(box, t, a)
    }

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
        val item = rows[i]
        if (h is Header && item is Section) {
            h.text.text = h.itemView.context.getString(R.string.section_count, item.label, item.files.size)
            val closed = item.label in collapsed
            h.arrow.rotation = if (closed) 0f else 180f
            h.itemView.setOnClickListener {
                if (!collapsed.remove(item.label)) collapsed += item.label
                rebuild()
            }
            return
        }
        val f = item as FileItem
        val v = h.itemView
        bindRow(v, f)
        v.findViewById<TextView>(R.id.meta).text = allMeta(f)
        v.setOnClickListener { onClick(f) }
        v.findViewById<ImageButton>(R.id.end).apply {
            visibility = View.VISIBLE
            setImageResource(R.drawable.ic_more_vert)
            contentDescription = context.getString(R.string.more)
            setOnClickListener { b -> onMore(b, f) }
        }
    }

    /** "1.9 MB  |  Downloads": size and the folder the file sits in. */
    private fun allMeta(f: FileItem): String {
        val u = Uri.parse(f.uri)
        val folder = when (u.scheme) {
            "file" -> u.path?.substringBeforeLast('/')?.substringAfterLast('/')
            else -> runCatching { android.provider.DocumentsContract.getDocumentId(u).substringAfter(':').substringBeforeLast('/', "").substringAfterLast('/') }.getOrNull()
        }?.takeIf { it.isNotEmpty() && it != "0" } ?: ctxInternal
        return listOf(formatSize(f.size), folder).joinToString("  |  ")
    }
}
