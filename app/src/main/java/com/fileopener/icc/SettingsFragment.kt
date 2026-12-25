package com.fileopener.icc

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import java.io.File

class SettingsFragment : Fragment() {
    private var accessRow: TextView? = null
    private var cacheRow: TextView? = null

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View = i.inflate(R.layout.fragment_settings, c, false)

    override fun onViewCreated(v: View, s: Bundle?) {
        val bar = TopBar(v)
        bar.title.setText(R.string.settings)
        bar.backTo(requireActivity())
        // Theme as a dropdown: System default / Light / Dark (stored 0 / 1 / 2).
        val names = arrayOf(getString(R.string.theme_system), getString(R.string.theme_light), getString(R.string.theme_dark))
        val field = v.findViewById<MaterialAutoCompleteTextView>(R.id.themeField)
        field.setAdapter(NoFilterAdapter(requireContext(), names.toList()))
        field.setDropDownBackgroundDrawable(androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.bg_popup))
        field.setText(names[Prefs.theme.coerceIn(0, 2)], false)
        field.setOnItemClickListener { _, _, pos, _ ->
            if (pos == Prefs.theme) return@setOnItemClickListener
            Prefs.theme = pos
            App.applyTheme(pos)
            // Some devices (MIUI and others) don't recreate on setDefaultNightMode; make sure the new theme shows.
            val act = requireActivity()
            field.post {
                val sys = android.content.res.Resources.getSystem().configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
                val wantNight = when (pos) { 1 -> false; 2 -> true; else -> sys == android.content.res.Configuration.UI_MODE_NIGHT_YES }
                val isNight = (act.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
                if (!act.isFinishing && wantNight != isNight) act.recreate()
            }
        }
        v.findViewById<View>(R.id.addFolder).setOnClickListener { (activity as MainActivity).pickFolder() }
        v.findViewById<TextView>(R.id.version).text = getString(R.string.version, BuildConfig.VERSION_NAME)
        buildExtra(v.findViewById(R.id.extra))
        reload()
    }

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    private fun header(parent: LinearLayout, text: Int) {
        parent.addView(TextView(requireContext(), null, 0, R.style.Small).apply {
            setText(text); setTextColor(requireContext().color(R.color.ink_body))
            typeface = androidx.core.content.res.ResourcesCompat.getFont(requireContext(), R.font.bvp_semibold)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(4); topMargin = dp(20); bottomMargin = dp(8)
        })
    }

    private fun card(parent: LinearLayout): LinearLayout = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card)
        parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** A tappable row with a title and a secondary line; returns the secondary TextView. */
    private fun row(card: LinearLayout, title: Int, sub: String, onClick: (() -> Unit)?): TextView {
        val r = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56); setPadding(dp(16), dp(10), dp(16), dp(10))
            if (onClick != null) {
                val tv = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId); setOnClickListener { onClick() }
            }
        }
        r.addView(TextView(requireContext()).apply { setText(title); textSize = 14f; setTextColor(requireContext().color(R.color.ink)) })
        val s = TextView(requireContext(), null, 0, R.style.Small).apply { text = sub }
        r.addView(s)
        card.addView(r)
        return s
    }

    private fun toggle(card: LinearLayout, title: Int, value: Boolean, set: (Boolean) -> Unit) {
        val sw = MaterialSwitch(requireContext()).apply {
            setText(title); textSize = 14f; setTextColor(requireContext().color(R.color.ink)); isChecked = value
            minHeight = dp(56); setPadding(dp(16), 0, dp(12), 0)
            setOnCheckedChangeListener { _, b -> set(b) }
        }
        card.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun buildExtra(root: LinearLayout) {
        header(root, R.string.storage_access)
        val access = card(root)
        accessRow = row(access, R.string.all_files_access, "") {
            val m = activity as MainActivity
            if (!Perms.has(m)) m.askPermission()
        }

        header(root, R.string.default_app)
        val def = card(root)
        row(def, R.string.set_as_default, getString(R.string.set_as_default_sub)) {
            startActivity(android.content.Intent(requireContext(), DefaultAppsActivity::class.java))
        }

        header(root, R.string.viewer)
        val viewer = card(root)
        toggle(viewer, R.string.remember_position, Prefs.rememberPosition) { Prefs.rememberPosition = it }
        toggle(viewer, R.string.word_wrap, Prefs.wrapText) { Prefs.wrapText = it }
        toggle(viewer, R.string.line_numbers, Prefs.lineNumbers) { Prefs.lineNumbers = it }

        header(root, R.string.storage)
        val st = card(root)
        row(st, R.string.clear_recent, getString(R.string.clear_recent_sub)) {
            Prefs.clearRecents()
            android.widget.Toast.makeText(requireContext(), R.string.done, android.widget.Toast.LENGTH_SHORT).show()
        }
        cacheRow = row(st, R.string.clear_cache, "") {
            requireContext().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            updateCache()
        }

        header(root, R.string.about)
        val about = card(root)
        row(about, R.string.app_name, "${getString(R.string.version, BuildConfig.VERSION_NAME)}  ·  ${BuildConfig.APPLICATION_ID}", null)
        row(about, R.string.privacy, getString(R.string.privacy_sub), null)
    }

    private fun dirSize(f: File): Long = if (f.isDirectory) f.listFiles()?.sumOf { dirSize(it) } ?: 0 else f.length()

    private fun updateCache() {
        cacheRow?.text = getString(R.string.cache_used, formatSize(dirSize(requireContext().cacheDir)))
    }

    fun reload() {
        val v = view ?: return
        val ctx = requireContext()
        accessRow?.setText(if (Perms.has(ctx)) R.string.access_granted else R.string.access_tap)
        updateCache()
        val list = v.findViewById<LinearLayout>(R.id.folderList)
        list.removeAllViews()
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

    override fun onResume() { super.onResume(); reload() }
    override fun onHiddenChanged(hidden: Boolean) { if (!hidden) reload() }
}

/** Dropdown list that always shows every option (AutoCompleteTextView would otherwise filter by the current text). */
class NoFilterAdapter(ctx: android.content.Context, private val items: List<String>) :
    android.widget.ArrayAdapter<String>(ctx, R.layout.item_dropdown, items) {
    private val none = object : android.widget.Filter() {
        override fun performFiltering(c: CharSequence?) = FilterResults().apply { values = items; count = items.size }
        override fun publishResults(c: CharSequence?, r: FilterResults?) = notifyDataSetChanged()
        override fun convertResultToString(v: Any?) = v?.toString() ?: ""
    }
    override fun getFilter(): android.widget.Filter = none
}
