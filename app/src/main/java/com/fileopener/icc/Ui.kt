package com.fileopener.icc

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Date
import java.util.Locale

fun View.applySystemInsets(top: Boolean = true, bottom: Boolean = true) {
    val t0 = paddingTop; val b0 = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, ins ->
        val bars = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = ins.getInsets(WindowInsetsCompat.Type.ime())
        v.updatePadding(left = bars.left, right = bars.right,
            top = if (top) t0 + bars.top else t0,
            bottom = if (bottom) b0 + maxOf(bars.bottom, ime.bottom) else b0)
        ins
    }
}

fun Context.color(id: Int) = ContextCompat.getColor(this, id)

fun formatSize(b: Long): String {
    if (b <= 0) return "0 B"
    val u = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = b.toDouble(); var i = 0
    while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
    return if (i == 0) "$b B" else String.format(Locale.US, if (v < 10) "%.1f %s" else "%.0f %s", v, u[i])
}

fun formatDate(c: Context, t: Long): String =
    if (t <= 0) "" else DateFormat.format("d MMM yyyy", Date(t)).toString()

fun metaLine(c: Context, f: FileItem): String {
    if (f.isDir) return formatDate(c, f.modified).ifEmpty { c.getString(R.string.folders) }
    val parts = mutableListOf(Kind.ext(f.name).uppercase().ifEmpty { c.getString(R.string.unknown) })
    if (f.missing) { parts += c.getString(stateLabel(f.state)); return parts.joinToString("  ·  ") }
    if (f.size > 0) parts += formatSize(f.size)
    formatDate(c, f.modified).takeIf { it.isNotEmpty() }?.let { parts += it }
    return parts.joinToString("  ·  ")
}

fun bindIcon(bg: View, icon: ImageView, f: FileItem) {
    val c = bg.context
    if (f.isDir) {
        bg.backgroundTintList = ColorStateList.valueOf(c.color(R.color.t_folder_bg))
        icon.setImageResource(R.drawable.ic_folder)
        icon.imageTintList = ColorStateList.valueOf(c.color(R.color.t_folder))
        return
    }
    val cat = f.kind?.category
    bg.backgroundTintList = ColorStateList.valueOf(c.color(cat?.bg ?: R.color.t_text_bg))
    icon.setImageResource(cat?.icon ?: R.drawable.ic_draft)
    icon.imageTintList = ColorStateList.valueOf(c.color(cat?.fg ?: R.color.t_text))
}

fun stateLabel(s: FileState): Int = when (s) {
    FileState.DELETED -> R.string.state_deleted
    FileState.NO_ACCESS -> R.string.state_no_access
    FileState.OK -> R.string.state_ok
}

fun bindRow(v: View, f: FileItem) {
    bindIcon(v.findViewById(R.id.iconBg), v.findViewById(R.id.icon), f)
    val name = v.findViewById<TextView>(R.id.name)
    val meta = v.findViewById<TextView>(R.id.meta)
    name.text = f.name
    meta.text = metaLine(v.context, f)
    // rows are recycled: always set both states
    meta.setTextColor(v.context.color(if (f.missing) R.color.red else R.color.ink_muted))
    val a = if (f.missing) 0.55f else 1f
    name.alpha = a
    v.findViewById<View>(R.id.iconBg).alpha = a
}

/** What a tap on a saved (recent) file does: opens it, or says exactly why it can't. */
fun openRecent(a: Context, f: FileItem, onRemoved: () -> Unit) {
    if (!f.missing) { openViewer(a, f); return }
    showMissingDialog(a, f, onRemoved)
}

fun showMissingDialog(a: Context, f: FileItem, onRemoved: () -> Unit) {
    val title = if (f.state == FileState.NO_ACCESS) R.string.no_access_title else R.string.deleted_title
    val body = if (f.state == FileState.NO_ACCESS) R.string.no_access_body else R.string.deleted_body
    val where = fileLocation(a, f)?.let { "\n\n" + a.getString(R.string.location) + ": " + it } ?: ""
    MaterialAlertDialogBuilder(a).setTitle(title)
        .setMessage(a.getString(body, f.name) + where)
        .setPositiveButton(R.string.remove_recent) { _, _ -> Prefs.removeRecent(f.uri); onRemoved() }
        .setNegativeButton(R.string.cancel, null)
        .show()
}

fun fileLocation(a: Context, f: FileItem): String? {
    val u = Uri.parse(f.uri)
    return when (u.scheme) {
        "file" -> u.path?.substringBeforeLast('/')
        else -> runCatching { DocumentsContract.getDocumentId(u).substringAfter(':').substringBeforeLast('/', "") }.getOrNull()?.let { "/$it" }
    }?.ifEmpty { null }
}

fun openViewer(a: Context, f: FileItem) {
    a.startActivity(Intent(a, ViewerActivity::class.java)
        .putExtra(ViewerActivity.EXTRA_URI, f.uri).putExtra(ViewerActivity.EXTRA_NAME, f.name)
        .putExtra(ViewerActivity.EXTRA_MIME, f.mime))
}

fun showSortMenu(anchor: View, current: Int = Prefs.sort, save: (Int) -> Unit = { Prefs.sort = it }, onChange: () -> Unit) {
    val m = PopupMenu(anchor.context, anchor)
    // ids keep the stored values of 1.0.0 (0 name, 1 date, 2 size) stable
    val order = listOf(0 to R.string.sort_name_az, 3 to R.string.sort_name_za, 1 to R.string.sort_newest, 4 to R.string.sort_oldest,
        2 to R.string.sort_largest, 5 to R.string.sort_smallest, 6 to R.string.sort_type)
    order.forEachIndexed { pos, (id, s) ->
        m.menu.add(0, id, pos, s).isCheckable = true
        if (current == id) m.menu.findItem(id).isChecked = true
    }
    m.menu.setGroupCheckable(0, true, true)
    m.setOnMenuItemClickListener { save(it.itemId); onChange(); true }
    m.show()
}

fun showFileInfo(a: Context, f: FileItem) {
    val ext = Kind.ext(f.name).uppercase()
    val location = fileLocation(a, f)
    val rows = listOf(
        R.string.status to a.getString(stateLabel(f.state)),
        R.string.name to f.name,
        R.string.format to (ext.ifEmpty { a.getString(R.string.unknown) }),
        R.string.type to a.getString(f.category.label),
        R.string.mime to (f.mime ?: a.getString(R.string.unknown)),
        R.string.size to (if (f.size > 0) "${formatSize(f.size)} (${String.format(Locale.US, "%,d", f.size)} B)" else a.getString(R.string.unknown)),
        R.string.modified to formatDate(a, f.modified).ifEmpty { a.getString(R.string.unknown) },
        R.string.location to (location ?: a.getString(R.string.unknown))
    )
    val msg = rows.joinToString("\n\n") { (k, v) -> a.getString(k) + ": " + v }
    val d = MaterialAlertDialogBuilder(a).setTitle(R.string.info).setMessage(msg)
        .setPositiveButton(R.string.ok, null)
        .setNeutralButton(R.string.copy_name) { _, _ ->
            a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("name", f.name))
        }
    if (!f.missing) d.setNegativeButton(R.string.share) { _, _ -> shareFile(a, f) }
    d.show()
}

/** Overflow menu for a file row: open, share, info and (optionally) remove from recents. */
fun showFileMenu(anchor: View, f: FileItem, onRemove: (() -> Unit)?) {
    val c = anchor.context
    val m = PopupMenu(c, anchor)
    if (!f.missing) {
        m.menu.add(0, 1, 1, R.string.open)
        m.menu.add(0, 2, 2, R.string.share)
    }
    m.menu.add(0, 3, 3, R.string.info)
    if (onRemove != null) m.menu.add(0, 4, 4, R.string.remove_recent)
    m.setOnMenuItemClickListener {
        when (it.itemId) {
            1 -> openViewer(c, f)
            2 -> shareFile(c, f)
            3 -> showFileInfo(c, f)
            4 -> onRemove?.invoke()
        }
        true
    }
    m.show()
}

class FileAdapter(
    private val onClick: (FileItem) -> Unit,
    private val endIcon: Int = 0,
    private val onEnd: ((View, FileItem) -> Unit)? = null
) : RecyclerView.Adapter<FileAdapter.VH>() {
    var items: List<FileItem> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v)

    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(LayoutInflater.from(p.context).inflate(R.layout.item_file, p, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, i: Int) {
        val f = items[i]
        bindRow(h.itemView, f)
        h.itemView.setOnClickListener { onClick(f) }
        val end = h.itemView.findViewById<ImageButton>(R.id.end)
        if (endIcon != 0 && !f.isDir) {
            end.visibility = View.VISIBLE
            end.setImageResource(endIcon)
            end.isClickable = true
            end.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            end.contentDescription = h.itemView.context.getString(R.string.more)
            end.setOnClickListener { v -> onEnd?.invoke(v, f) }
        } else if (f.isDir) {
            end.visibility = View.VISIBLE
            end.setImageResource(R.drawable.ic_chevron_right)
            end.isClickable = false
            end.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } else end.visibility = View.GONE
    }
}

class TopBar(root: View) {
    val back: ImageButton = root.findViewById(R.id.back)
    val title: TextView = root.findViewById(R.id.title)
    val a1: ImageButton = root.findViewById(R.id.action1)
    val a2: ImageButton = root.findViewById(R.id.action2)
    val a3: ImageButton = root.findViewById(R.id.action3)

    fun action(b: ImageButton, icon: Int, desc: Int, click: (View) -> Unit) {
        b.visibility = View.VISIBLE
        b.setImageResource(icon)
        b.contentDescription = b.context.getString(desc)
        b.setOnClickListener(click)
    }

    fun backTo(a: androidx.activity.ComponentActivity) {
        back.visibility = View.VISIBLE
        title.setPaddingRelative(4, 0, title.paddingEnd, 0)
        back.setOnClickListener { a.onBackPressedDispatcher.onBackPressed() }
    }
}
