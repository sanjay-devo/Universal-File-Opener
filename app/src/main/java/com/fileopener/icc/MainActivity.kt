package com.fileopener.icc

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView

class MainActivity : AppCompatActivity() {
    private lateinit var nav: BottomNavigationView
    private val tags = mapOf(R.id.nav_home to "home", R.id.nav_files to "files", R.id.nav_recent to "recent")
    private var hadPermission = false

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            Storage.addFolder(this, uri)
            refreshStorageViews()
        }
    }

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            openViewer(this, Storage.describe(this, uri))
        }
    }

    private val legacyPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onPermissionGranted()
    }

    fun pickFolder() = runCatching { folderPicker.launch(null) }
    fun pickFile() = runCatching { filePicker.launch(arrayOf("*/*")) }
    fun select(id: Int) { nav.selectedItemId = id }
    fun askPermission() = Perms.request(this, legacyPerm)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val root = findViewById<android.view.View>(R.id.root)
        // Top inset on the root; the bottom bar pads itself for the navigation bar so its background
        // runs edge to edge under the gesture handle (no cut-off band). Keyboard still lifts content.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val bars = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val ime = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, if (ime.bottom > bars.bottom) ime.bottom - bars.bottom else 0)
            ins
        }
        nav = findViewById(R.id.nav)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(nav) { v, ins ->
            val b = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, 0, v.paddingRight, b)
            ins
        }
        nav.setOnItemSelectedListener { show(tags[it.itemId] ?: "home"); true }
        nav.setOnItemReselectedListener {
            if (isSettingsShown()) show(tags[it.itemId] ?: "home")
            else if (it.itemId == R.id.nav_files) (current() as? FilesFragment)?.toRoot()
        }
        if (savedInstanceState == null) show("home")
        hadPermission = Perms.has(this)
        if (Storage.index.isEmpty() && !Storage.scanning && (hadPermission || Storage.folders(this).isNotEmpty())) Storage.rescan(this)
        // Ask for full storage access right at startup so browsing, search and categories work everywhere.
        if (!hadPermission && savedInstanceState == null) Perms.ask(this, legacyPerm)
        Storage.startWatching(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isSettingsShown()) { show(tags[nav.selectedItemId] ?: "home"); return }
                val f = current()
                if (f is FilesFragment && f.goUp()) return
                if (nav.selectedItemId != R.id.nav_home) { nav.selectedItemId = R.id.nav_home; return }
                finish()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        // Returning from the system "All files access" screen.
        if (!hadPermission && Perms.has(this)) onPermissionGranted()
        else Storage.quickRefresh(this)
    }

    private fun onPermissionGranted() {
        hadPermission = true
        Storage.rescan(this)
        Storage.startWatching(this)
        refreshStorageViews()
    }

    private fun refreshStorageViews() {
        (supportFragmentManager.findFragmentByTag("files") as? FilesFragment)?.reload()
        (supportFragmentManager.findFragmentByTag("settings") as? SettingsFragment)?.reload()
    }

    fun openSettings() = show("settings")

    private fun isSettingsShown() = supportFragmentManager.findFragmentByTag("settings")?.isVisible == true

    private fun current(): Fragment? = supportFragmentManager.fragments.firstOrNull { it.isVisible }

    private fun show(tag: String) {
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        fm.fragments.forEach { if (it.tag != tag) tx.hide(it) }
        val existing = fm.findFragmentByTag(tag)
        if (existing != null) tx.show(existing) else tx.add(R.id.container, when (tag) {
            "files" -> FilesFragment()
            "recent" -> RecentFragment()
            "settings" -> SettingsFragment()
            else -> HomeFragment()
        }, tag)
        tx.commitNow()
    }
}
