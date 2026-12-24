package com.fileopener.icc

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import java.util.concurrent.Executors

class FilesFragment : Fragment() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val stack = ArrayList<FileItem>()
    private lateinit var bar: TopBar
    private lateinit var adapter: FileAdapter
    private lateinit var empty: View
    private lateinit var progress: View
    private var raw: List<FileItem> = emptyList()
    private var token = 0

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View = i.inflate(R.layout.screen_list, c, false)

    override fun onViewCreated(v: View, s: Bundle?) {
        bar = TopBar(v)
        bar.back.setOnClickListener { goUp() }
        bar.action(bar.a1, R.drawable.ic_sort, R.string.sort) { showSortMenu(it) { show(raw) } }
        bar.action(bar.a2, R.drawable.ic_add, R.string.add_folder) { (activity as MainActivity).pickFolder() }
        bar.action(bar.a3, R.drawable.ic_settings, R.string.settings) { (activity as MainActivity).openSettings() }
        empty = v.findViewById(R.id.empty)
        progress = v.findViewById(R.id.progress)
        adapter = FileAdapter({ f ->
            if (f.isDir) { stack += f; reload() } else openViewer(requireContext(), f)
        }, R.drawable.ic_more_vert) { anchor, f -> showFileMenu(anchor, f, null) }
        v.findViewById<RecyclerView>(R.id.list).apply { layoutManager = LinearLayoutManager(context); adapter = this@FilesFragment.adapter }
        v.findViewById<MaterialButton>(R.id.emptyAction).setOnClickListener {
            val m = activity as MainActivity
            if (!Perms.has(m)) m.askPermission() else m.pickFolder()
        }
        reload()
    }

    fun toRoot() { if (stack.isNotEmpty()) { stack.clear(); reload() } }

    fun goUp(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.size - 1); reload(); return true
    }

    fun reload() {
        if (!isAdded) return
        val ctx = requireContext().applicationContext
        val cur = stack.lastOrNull()
        bar.title.text = cur?.name ?: getString(R.string.browse)
        bar.back.visibility = if (cur != null) View.VISIBLE else View.GONE
        bar.title.setPaddingRelative(if (cur != null) 4 else (12 * resources.displayMetrics.density).toInt(), 0, 0, 0)
        val t = ++token
        progress.visibility = View.VISIBLE
        io.execute {
            val list = runCatching {
                if (cur == null) Storage.roots(ctx)
                else Storage.children(ctx, Uri.parse(cur.uri))
            }.getOrDefault(emptyList())
            main.post { if (t == token && isAdded) { progress.visibility = View.GONE; raw = list; show(list) } }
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
