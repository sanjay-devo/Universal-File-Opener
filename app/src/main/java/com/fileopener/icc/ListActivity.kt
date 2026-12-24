package com.fileopener.icc

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton

/** Search screen, or a category list when EXTRA_CATEGORY is set. */
class ListActivity : AppCompatActivity() {
    companion object { const val EXTRA_CATEGORY = "category" }

    private var category: Category? = null
    private lateinit var adapter: FileAdapter
    private lateinit var query: EditText
    private val listener: () -> Unit = { refresh() }
    private val folderPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) Storage.addFolder(this, uri)
    }

    override fun onCreate(s: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(s)
        setContentView(R.layout.screen_list)
        findViewById<View>(R.id.root).applySystemInsets()
        category = intent.getStringExtra(EXTRA_CATEGORY)?.let { runCatching { Category.valueOf(it) }.getOrNull() }
        val bar = TopBar(findViewById(R.id.root))
        bar.backTo(this)
        query = findViewById(R.id.query)
        adapter = FileAdapter({ openViewer(this, it) }, R.drawable.ic_more_vert) { anchor, f -> showFileMenu(anchor, f, null) }
        findViewById<RecyclerView>(R.id.list).apply { layoutManager = LinearLayoutManager(context); adapter = this@ListActivity.adapter }
        findViewById<MaterialButton>(R.id.emptyAction).setOnClickListener { runCatching { folderPicker.launch(null) } }

        val cat = category
        if (cat != null) {
            bar.title.setText(cat.label)
            bar.action(bar.a1, R.drawable.ic_sort, R.string.sort) { showSortMenu(it) { refresh() } }
            findViewById<ImageView>(R.id.emptyIcon).setImageResource(cat.icon)
        } else {
            bar.title.setText(R.string.search_files)
            findViewById<View>(R.id.searchBox).visibility = View.VISIBLE
            findViewById<ImageView>(R.id.emptyIcon).setImageResource(R.drawable.ic_search)
            val clear = findViewById<View>(R.id.clearQuery)
            clear.setOnClickListener { query.setText("") }
            query.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) { clear.visibility = if (e.isNullOrEmpty()) View.GONE else View.VISIBLE; refresh() }
            })
            query.requestFocus()
            query.postDelayed({ getSystemService(InputMethodManager::class.java)?.showSoftInput(query, 0) }, 150)
        }
    }

    private fun refresh() {
        val hasFolders = Perms.has(this) || Storage.folders(this).isNotEmpty()
        val cat = category
        val q = query.text.toString().trim().lowercase()
        val src = Storage.index
        val list: List<FileItem> = when {
            cat != null -> Storage.sorted(src.filter { it.category == cat })
            q.isEmpty() -> emptyList()
            else -> {
                val q2 = q.removePrefix(".")
                val seen = HashSet<String>()
                (Prefs.recents() + src).filter {
                    val n = it.name.lowercase()
                    (n.contains(q) || Kind.ext(n) == q2) && seen.add(it.uri)
                }.let { Storage.sorted(it) }
            }
        }
        adapter.items = list
        findViewById<View>(R.id.progress).visibility = if (Storage.scanning) View.VISIBLE else View.GONE
        val empty = findViewById<View>(R.id.empty)
        val action = findViewById<MaterialButton>(R.id.emptyAction)
        val title = findViewById<TextView>(R.id.emptyTitle)
        val sub = findViewById<TextView>(R.id.emptySub)
        val showEmpty = list.isEmpty() && (cat != null || q.isNotEmpty() || !hasFolders) && !(Storage.scanning && src.isEmpty())
        empty.visibility = if (showEmpty) View.VISIBLE else View.GONE
        if (!hasFolders) {
            title.setText(R.string.no_folders); sub.setText(R.string.no_folders_sub); sub.visibility = View.VISIBLE
            action.setText(R.string.add_folder); action.visibility = View.VISIBLE
        } else {
            title.setText(R.string.no_results); sub.visibility = View.GONE; action.visibility = View.GONE
        }
    }

    override fun onResume() { super.onResume(); Storage.addListener(listener); refresh() }
    override fun onPause() { super.onPause(); Storage.removeListener(listener) }
}
