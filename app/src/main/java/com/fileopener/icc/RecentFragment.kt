package com.fileopener.icc

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class RecentFragment : Fragment() {
    private lateinit var adapter: FileAdapter
    private lateinit var bar: TopBar

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View = i.inflate(R.layout.screen_list, c, false)

    override fun onViewCreated(v: View, s: Bundle?) {
        bar = TopBar(v)
        bar.title.setText(R.string.recent)
        bar.action(bar.a1, R.drawable.ic_delete, R.string.clear) { Prefs.clearRecents(); refresh() }
        bar.action(bar.a3, R.drawable.ic_settings, R.string.settings) { (activity as MainActivity).openSettings() }
        adapter = FileAdapter({ openViewer(requireContext(), it) }, R.drawable.ic_more_vert) { anchor, f ->
            showFileMenu(anchor, f) { Prefs.removeRecent(f.uri); refresh() }
        }
        v.findViewById<RecyclerView>(R.id.list).apply { layoutManager = LinearLayoutManager(context); adapter = this@RecentFragment.adapter }
        v.findViewById<TextView>(R.id.emptyTitle).setText(R.string.no_recent)
        v.findViewById<ImageView>(R.id.emptyIcon).setImageResource(R.drawable.ic_history)
    }

    private fun refresh() {
        val list = Prefs.recents()
        adapter.items = list
        requireView().findViewById<View>(R.id.empty).visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        bar.a1.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    override fun onResume() { super.onResume(); refresh() }
    override fun onHiddenChanged(hidden: Boolean) { if (!hidden) refresh() }
}
