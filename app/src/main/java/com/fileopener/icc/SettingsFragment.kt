package com.fileopener.icc

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.fragment.app.Fragment

class SettingsFragment : Fragment() {
    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View = i.inflate(R.layout.fragment_settings, c, false)

    override fun onViewCreated(v: View, s: Bundle?) {
        TopBar(v).title.setText(R.string.settings)
        val g = v.findViewById<RadioGroup>(R.id.themeGroup)
        g.check(when (Prefs.theme) { 1 -> R.id.themeLight; 2 -> R.id.themeDark; else -> R.id.themeSystem })
        g.setOnCheckedChangeListener { _, id ->
            val m = when (id) { R.id.themeLight -> 1; R.id.themeDark -> 2; else -> 0 }
            if (m != Prefs.theme) { Prefs.theme = m; App.applyTheme(m) }
        }
        v.findViewById<View>(R.id.addFolder).setOnClickListener { (activity as MainActivity).pickFolder() }
        v.findViewById<TextView>(R.id.version).text = getString(R.string.version, BuildConfig.VERSION_NAME)
        reload()
    }

    fun reload() {
        val v = view ?: return
        val list = v.findViewById<LinearLayout>(R.id.folderList)
        list.removeAllViews()
        val ctx = requireContext()
        Storage.folders(ctx).forEach { tree ->
            val f = Storage.folderRoot(ctx, tree)
            val row = layoutInflater.inflate(R.layout.item_file, list, false)
            bindRow(row, f)
            row.findViewById<TextView>(R.id.meta).text = tree.lastPathSegment?.substringAfter(':')?.ifEmpty { "/" } ?: ""
            row.findViewById<ImageButton>(R.id.end).apply {
                visibility = View.VISIBLE; setImageResource(R.drawable.ic_close); contentDescription = getString(R.string.remove)
                setOnClickListener { Storage.removeFolder(ctx, tree); reload() }
            }
            list.addView(row)
        }
    }

    override fun onHiddenChanged(hidden: Boolean) { if (!hidden) reload() }
}
