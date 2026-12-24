package com.fileopener.icc

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class FileItem(
    val uri: String,
    val name: String,
    val size: Long,
    val modified: Long,
    val mime: String?,
    val isDir: Boolean = false,
    val opened: Long = 0L
) {
    val kind: Kind? get() = if (isDir) null else Kind.of(name, mime)
}

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    }

    var theme: Int
        get() = sp.getInt("theme", 0)
        set(v) = sp.edit().putInt("theme", v).apply()

    /** 0 name, 1 date, 2 size */
    var sort: Int
        get() = sp.getInt("sort", 0)
        set(v) = sp.edit().putInt("sort", v).apply()

    fun recents(): List<FileItem> {
        val arr = runCatching { JSONArray(sp.getString("recents", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            FileItem(o.optString("u"), o.optString("n"), o.optLong("s"), o.optLong("m"),
                o.optString("t").ifEmpty { null }, false, o.optLong("o"))
        }
    }

    fun addRecent(f: FileItem) {
        val list = recents().filter { it.uri != f.uri }.toMutableList()
        list.add(0, f.copy(opened = System.currentTimeMillis()))
        save(list.take(50))
    }

    fun removeRecent(uri: String) = save(recents().filter { it.uri != uri })

    fun clearRecents() = save(emptyList())

    private fun save(list: List<FileItem>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("u", it.uri).put("n", it.name).put("s", it.size).put("m", it.modified)
                .put("t", it.mime ?: "").put("o", it.opened))
        }
        sp.edit().putString("recents", arr.toString()).apply()
    }
}
