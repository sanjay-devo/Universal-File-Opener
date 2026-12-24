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
    private val tags = mapOf(R.id.nav_home to "home", R.id.nav_files to "files", R.id.nav_recent to "recent", R.id.nav_settings to "settings")

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            Storage.addFolder(this, uri)
            (supportFragmentManager.findFragmentByTag("files") as? FilesFragment)?.reload()
            (supportFragmentManager.findFragmentByTag("settings") as? SettingsFragment)?.reload()
        }
    }

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            openViewer(this, Storage.describe(this, uri))
        }
    }

    fun pickFolder() = runCatching { folderPicker.launch(null) }
    fun pickFile() = runCatching { filePicker.launch(arrayOf("*/*")) }
    fun select(id: Int) { nav.selectedItemId = id }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<android.view.View>(R.id.root).applySystemInsets()
        nav = findViewById(R.id.nav)
        nav.setOnItemSelectedListener { show(it.itemId); true }
        nav.setOnItemReselectedListener { if (it.itemId == R.id.nav_files) (current() as? FilesFragment)?.toRoot() }
        if (savedInstanceState == null) show(R.id.nav_home)
        if (Storage.index.isEmpty() && !Storage.scanning && Storage.folders(this).isNotEmpty()) Storage.rescan(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val f = current()
                if (f is FilesFragment && f.goUp()) return
                if (nav.selectedItemId != R.id.nav_home) { nav.selectedItemId = R.id.nav_home; return }
                finish()
            }
        })
    }

    private fun current(): Fragment? = supportFragmentManager.fragments.firstOrNull { it.isVisible }

    private fun show(id: Int) {
        val tag = tags[id] ?: return
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        fm.fragments.forEach { if (it.tag != tag) tx.hide(it) }
        val existing = fm.findFragmentByTag(tag)
        if (existing != null) tx.show(existing) else tx.add(R.id.container, when (id) {
            R.id.nav_files -> FilesFragment()
            R.id.nav_recent -> RecentFragment()
            R.id.nav_settings -> SettingsFragment()
            else -> HomeFragment()
        }, tag)
        tx.commitNow()
    }
}
