package com.fileopener.icc

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Whether a saved file can still be opened. */
enum class FileState { OK, DELETED, NO_ACCESS }

data class FileItem(
    val uri: String,
    val name: String,
    val size: Long,
    val modified: Long,
    val mime: String?,
    val isDir: Boolean = false,
    val opened: Long = 0L,
    /** Live state of a saved (recent) file: never stored, filled in by [Storage.check]. */
    val state: FileState = FileState.OK
) {
    val missing: Boolean get() = state != FileState.OK
    val kind: Kind? get() = if (isDir) null else Kind.of(name, mime)
    val category: Category get() = kind?.category ?: Category.OTHER
}

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    }

    var theme: Int
        get() = sp.getInt("theme", 0)
        set(v) = sp.edit().putInt("theme", v).apply()

    /** 0 name A-Z, 1 newest, 2 largest, 3 name Z-A, 4 oldest, 5 smallest, 6 type */
    /** Sort for the all-files list in Browse; newest first by default, like a file manager's Recent. */
    var allSort: Int
        get() = sp.getInt("all_sort", 1)
        set(v) = sp.edit().putInt("all_sort", v).apply()

    var sort: Int
        get() = sp.getInt("sort", 0)
        set(v) = sp.edit().putInt("sort", v).apply()

    var permAsked: Boolean
        get() = sp.getBoolean("perm_asked", false)
        set(v) = sp.edit().putBoolean("perm_asked", v).apply()

    var rememberPosition: Boolean
        get() = sp.getBoolean("remember_pos", true)
        set(v) = sp.edit().putBoolean("remember_pos", v).apply()

    var wrapText: Boolean
        get() = sp.getBoolean("wrap", true)
        set(v) = sp.edit().putBoolean("wrap", v).apply()

    var textZoom: Int
        get() = sp.getInt("text_zoom", 100)
        set(v) = sp.edit().putInt("text_zoom", v).apply()

    var lineNumbers: Boolean
        get() = sp.getBoolean("line_numbers", false)
        set(v) = sp.edit().putBoolean("line_numbers", v).apply()

    /** Last viewed page per file uri (PDF / paged documents). */
    fun position(uri: String): Int =
        runCatching { JSONObject(sp.getString("positions", "{}")!!).optInt(uri, 0) }.getOrDefault(0)

    fun savePosition(uri: String, page: Int) {
        val o = runCatching { JSONObject(sp.getString("positions", "{}")!!) }.getOrDefault(JSONObject())
        o.remove(uri)
        if (page > 0) o.put(uri, page)
        // keep the map small: drop oldest keys beyond 200
        val keys = o.keys().asSequence().toList()
        if (keys.size > 200) keys.take(keys.size - 200).forEach { o.remove(it) }
        sp.edit().putString("positions", o.toString()).apply()
    }

    fun recents(): List<FileItem> {
        val arr = runCatching { JSONArray(sp.getString("recents", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            FileItem(o.optString("u"), o.optString("n"), o.optLong("s"), o.optLong("m"),
                o.optString("t").ifEmpty { null }, false, o.optLong("o"))
        }
    }

    fun addRecent(f: FileItem) {
        val old = recents().firstOrNull { it.uri == f.uri }
        val list = recents().filter { it.uri != f.uri }.toMutableList()
        list.add(0, f.copy(size = if (f.size > 0) f.size else old?.size ?: 0, modified = if (f.modified > 0) f.modified else old?.modified ?: 0,
            opened = System.currentTimeMillis(), state = FileState.OK))
        save(list.take(50))
    }

    fun removeRecent(uri: String) = save(recents().filter { it.uri != uri })

    fun clearRecents() = save(emptyList())

    /** Drops every recent whose file was deleted or can no longer be read. */
    fun removeRecents(uris: Collection<String>) { val set = uris.toSet(); save(recents().filter { it.uri !in set }) }

    /** Saves fresher size and date for recents that still exist (keeps order and open time). */
    fun updateRecentMeta(fresh: List<FileItem>) {
        val byUri = fresh.filter { !it.missing }.associateBy { it.uri }
        if (byUri.isEmpty()) return
        save(recents().map { r -> byUri[r.uri]?.let { n -> r.copy(size = if (n.size > 0) n.size else r.size, modified = if (n.modified > 0) n.modified else r.modified) } ?: r })
    }

    private fun save(list: List<FileItem>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("u", it.uri).put("n", it.name).put("s", it.size).put("m", it.modified)
                .put("t", it.mime ?: "").put("o", it.opened))
        }
        sp.edit().putString("recents", arr.toString()).apply()
    }
}
