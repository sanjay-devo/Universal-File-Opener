package com.fileopener.icc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.widget.NestedScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.File

/**
 * Settings › Set as default.
 * Each file type has its own "Open with" alias (see AndroidManifest). A switch turns that alias on or off,
 * and "Set default" walks Android's own flow: if no app is default the system picker opens (choose this app,
 * then Always); if another app is default, that app's settings open so its default can be cleared first.
 * Android does not let an app make itself default silently, so the user confirms once per type.
 */
class DefaultAppsActivity : AppCompatActivity() {

    enum class Type(val alias: String, val label: Int, val mime: String, val ext: String) {
        PDF("OpenPdf", R.string.cat_pdf, "application/pdf", "pdf"),
        WORD("OpenWord", R.string.def_word, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx"),
        EXCEL("OpenExcel", R.string.def_excel, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx"),
        PPT("OpenPpt", R.string.def_ppt, "application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx"),
        TEXT("OpenText", R.string.def_text, "text/plain", "txt"),
        IMAGE("OpenImage", R.string.cat_images, "image/png", "png"),
        ARCHIVE("OpenArchive", R.string.cat_archives, "application/zip", "zip"),
        OTHER("OpenOther", R.string.def_other, "application/octet-stream", "bin")
    }

    private enum class State { OURS, NONE, OTHER, OFF }

    companion object {
        const val EXTRA_PROBE = "com.fileopener.icc.DEFAULT_PROBE"

        fun component(c: Context, t: Type) = ComponentName(c.packageName, c.packageName + "." + t.alias)

        fun isOn(c: Context, t: Type): Boolean = when (c.packageManager.getComponentEnabledSetting(component(c, t))) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
            else -> true // default state = enabled in the manifest
        }

        fun setOn(c: Context, t: Type, on: Boolean) {
            c.packageManager.setComponentEnabledSetting(component(c, t),
                if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP)
        }
    }

    private class Row(val type: Type, val sw: MaterialSwitch, val status: TextView, val btn: MaterialButton)
    private val rows = ArrayList<Row>()
    private lateinit var allSwitch: MaterialSwitch
    private lateinit var allStatus: TextView
    private var syncing = false

    // "Set default" flow, one type at a time (a queue for "Make default for all").
    private val queue = ArrayDeque<Type>()
    private var current: Type? = null
    private var probed = false
    private var visitedSettings = false

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    override fun onCreate(s: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(s)
        val root = LinearLayout(this).apply { id = R.id.root; orientation = LinearLayout.VERTICAL; setBackgroundColor(color(R.color.appbase)) }
        layoutInflater.inflate(R.layout.view_topbar, root, true)
        val scroll = NestedScrollView(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(24)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        root.applySystemInsets()
        val bar = TopBar(root)
        bar.title.setText(R.string.set_as_default)
        bar.backTo(this)

        body.addView(TextView(this, null, 0, R.style.Small).apply { setText(R.string.def_help); setPadding(dp(4), dp(8), dp(4), dp(12)) })

        // All files
        val allCard = card(body)
        allSwitch = MaterialSwitch(this)
        allStatus = TextView(this, null, 0, R.style.Small)
        val allBtn = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle)
        line(allCard, getString(R.string.all_files_types), allStatus, allBtn, allSwitch)
        allBtn.setText(R.string.set_all_default)
        allBtn.setOnClickListener { startQueue(Type.entries.filter { isOn(this, it) }) }
        allSwitch.setOnCheckedChangeListener { _, on ->
            if (syncing) return@setOnCheckedChangeListener
            Type.entries.forEach { setOn(this, it, on) }
            refresh()
        }

        body.addView(TextView(this, null, 0, R.style.Small).apply {
            setText(R.string.default_app); setTextColor(color(R.color.ink_body))
            typeface = androidx.core.content.res.ResourcesCompat.getFont(this@DefaultAppsActivity, R.font.bvp_semibold)
            setPadding(dp(4), dp(20), 0, dp(8))
        })
        val types = card(body)
        Type.entries.forEach { t ->
            val sw = MaterialSwitch(this)
            val st = TextView(this, null, 0, R.style.Small)
            val btn = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply { setText(R.string.set_default) }
            line(types, getString(t.label), st, btn, sw)
            btn.setOnClickListener { startQueue(listOf(t)) }
            sw.setOnCheckedChangeListener { _, on -> if (!syncing) { setOn(this, t, on); refresh() } }
            rows += Row(t, sw, st, btn)
        }
        refresh()
    }

    private fun card(parent: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card)
        parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** Title + status on the left, "Set default" button and the on/off switch on the right. */
    private fun line(card: LinearLayout, title: String, status: TextView, btn: MaterialButton, sw: MaterialSwitch) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64); setPadding(dp(16), dp(8), dp(8), dp(8))
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply { text = title; textSize = 14f; setTextColor(color(R.color.ink)) })
        texts.addView(status)
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btn.setTextColor(color(R.color.green)); btn.textSize = 12f; btn.isAllCaps = false
        r.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        r.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(r)
    }

    private fun probeIntent(t: Type): Intent {
        val dir = File(cacheDir, "default_probe").apply { mkdirs() }
        val f = File(dir, "sample." + t.ext)
        if (!f.exists()) f.writeText(" ")
        val u: Uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        return Intent(Intent.ACTION_VIEW).setDataAndType(u, t.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(EXTRA_PROBE, true)
    }

    /** Which app Android opens this type in right now, without asking. */
    private fun stateOf(t: Type): Pair<State, String?> {
        if (!isOn(this, t)) return State.OFF to null
        val ri = runCatching { packageManager.resolveActivity(probeIntent(t), PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
            ?: return State.NONE to null
        val pkg = ri.activityInfo?.packageName ?: return State.NONE to null
        if (pkg == packageName) return State.OURS to null
        // The system chooser ("android" / ResolverActivity) means nothing is set as default yet.
        val name = ri.activityInfo.name ?: ""
        if (pkg == "android" || name.contains("ResolverActivity") || name.contains("Chooser")) return State.NONE to null
        val label = runCatching { ri.loadLabel(packageManager).toString() }.getOrDefault(pkg)
        return State.OTHER to label
    }

    private fun refresh() {
        syncing = true
        var allOurs = true
        rows.forEach { r ->
            val (st, other) = stateOf(r.type)
            r.sw.isChecked = st != State.OFF
            r.btn.visibility = if (st == State.OURS || st == State.OFF) View.GONE else View.VISIBLE
            r.status.text = when (st) {
                State.OURS -> getString(R.string.def_is_default)
                State.NONE -> getString(R.string.def_none)
                State.OTHER -> getString(R.string.def_other_app, other)
                State.OFF -> getString(R.string.def_off)
            }
            r.status.setTextColor(color(if (st == State.OURS) R.color.green else R.color.ink_muted))
            if (st != State.OURS) allOurs = false
        }
        val anyOn = Type.entries.any { isOn(this, it) }
        allSwitch.isChecked = anyOn
        allStatus.text = when {
            !anyOn -> getString(R.string.def_off)
            allOurs -> getString(R.string.def_is_default)
            else -> getString(R.string.set_as_default_sub)
        }
        allStatus.setTextColor(color(if (allOurs && anyOn) R.color.green else R.color.ink_muted))
        syncing = false
    }

    private fun startQueue(types: List<Type>) {
        queue.clear(); queue.addAll(types)
        next()
    }

    private fun next() {
        while (true) {
            val t = queue.removeFirstOrNull() ?: run { current = null; refresh(); return }
            if (stateOf(t).first == State.OURS || !isOn(this, t)) continue
            current = t; probed = false; visitedSettings = false
            act(t)
            return
        }
    }

    private fun act(t: Type) {
        val (st, _) = stateOf(t)
        when (st) {
            State.NONE -> {
                probed = true
                Toast.makeText(this, getString(R.string.def_choose_always, getString(R.string.app_name)), Toast.LENGTH_LONG).show()
                runCatching { startActivity(probeIntent(t)) }.onFailure { next() }
            }
            State.OTHER -> {
                val ri = packageManager.resolveActivity(probeIntent(t), PackageManager.MATCH_DEFAULT_ONLY)
                val pkg = ri?.activityInfo?.packageName ?: run { next(); return }
                visitedSettings = true
                Toast.makeText(this, getString(R.string.def_clear_hint, ri.loadLabel(packageManager)), Toast.LENGTH_LONG).show()
                runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) }
                    .onFailure { next() }
            }
            else -> next()
        }
    }

    override fun onResume() {
        super.onResume()
        val t = current
        if (t == null) { refresh(); return }
        when (stateOf(t).first) {
            State.OURS -> next()
            // Came back from the other app's settings with its default cleared: show the picker now.
            State.NONE -> if (visitedSettings && !probed) act(t) else next()
            // Still another app (default not cleared, or user picked another app): move on.
            else -> next()
        }
    }
}
