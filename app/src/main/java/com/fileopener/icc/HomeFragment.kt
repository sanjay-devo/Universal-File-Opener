package com.fileopener.icc

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment

class HomeFragment : Fragment() {
    private lateinit var grid: GridLayout
    private lateinit var recentList: LinearLayout
    private lateinit var recentHeader: View
    private val counts = mutableMapOf<Category, TextView>()
    private val listener: () -> Unit = { updateCounts() }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View = i.inflate(R.layout.fragment_home, c, false)

    override fun onViewCreated(v: View, s: Bundle?) {
        grid = v.findViewById(R.id.grid)
        recentList = v.findViewById(R.id.recentList)
        recentHeader = v.findViewById(R.id.recentHeader)
        v.findViewById<View>(R.id.settings).setOnClickListener { (activity as MainActivity).openSettings() }
        v.findViewById<View>(R.id.search).setOnClickListener { startActivity(Intent(requireContext(), ListActivity::class.java)) }
        v.findViewById<View>(R.id.browse).setOnClickListener { (activity as MainActivity).pickFile() }
        v.findViewById<View>(R.id.banner).setOnClickListener { (activity as MainActivity).pickFile() }
        v.findViewById<View>(R.id.seeAll).setOnClickListener { (activity as MainActivity).select(R.id.nav_recent) }
        buildGrid()
    }

    private fun buildGrid() {
        val inf = LayoutInflater.from(requireContext())
        val gap = (resources.displayMetrics.density * 4).toInt()
        Category.entries.forEach { cat ->
            val t = inf.inflate(R.layout.item_category, grid, false)
            t.backgroundTintList = ColorStateList.valueOf(requireContext().color(cat.bg))
            t.findViewById<ImageView>(R.id.icon).apply {
                setImageResource(cat.icon); imageTintList = ColorStateList.valueOf(requireContext().color(cat.fg))
            }
            t.findViewById<TextView>(R.id.label).setText(cat.label)
            counts[cat] = t.findViewById(R.id.count)
            t.layoutParams = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                // fixed tile height: without it rows stretch to fill the screen when Recent is empty
                width = 0; height = (resources.displayMetrics.density * 92).toInt(); setMargins(gap, gap, gap, gap)
            }
            t.setOnClickListener {
                startActivity(Intent(requireContext(), ListActivity::class.java).putExtra(ListActivity.EXTRA_CATEGORY, cat.name))
            }
            grid.addView(t)
        }
    }

    private fun updateCounts() {
        if (!isAdded) return
        val hasFolders = Perms.has(requireContext()) || Storage.folders(requireContext()).isNotEmpty()
        val idx = Storage.index
        counts.forEach { (cat, tv) ->
            tv.text = when {
                !hasFolders -> getString(R.string.allow_access)
                Storage.scanning && idx.isEmpty() -> getString(R.string.scanning)
                else -> getString(R.string.files_count, idx.count { it.category == cat })
            }
        }
    }

    private fun updateRecents() {
        recentList.removeAllViews()
        val rec = Prefs.recents().take(5)
        recentHeader.visibility = if (rec.isEmpty()) View.GONE else View.VISIBLE
        recentList.visibility = recentHeader.visibility
        val inf = LayoutInflater.from(requireContext())
        val rows = rec.map { f ->
            val row = inf.inflate(R.layout.item_file, recentList, false)
            bindRow(row, f)
            row.setOnClickListener { openViewer(requireContext(), f) }
            recentList.addView(row)
            row
        }
        if (rec.isEmpty()) return
        val gen = ++checkGen
        Storage.checkAll(requireContext(), rec) { checked ->
            if (gen != checkGen || view == null) return@checkAll
            Prefs.updateRecentMeta(checked)
            checked.forEachIndexed { i, f ->
                val row = rows.getOrNull(i) ?: return@forEachIndexed
                bindRow(row, f)
                row.setOnClickListener { openRecent(requireContext(), f) { updateRecents() } }
            }
        }
    }

    private var checkGen = 0

    override fun onResume() {
        super.onResume()
        Storage.addListener(listener)
        updateCounts(); updateRecents()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        if (!hidden) { updateCounts(); updateRecents() }
    }

    override fun onPause() {
        super.onPause()
        Storage.removeListener(listener)
    }
}
