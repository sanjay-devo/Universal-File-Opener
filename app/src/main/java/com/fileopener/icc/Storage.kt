package com.fileopener.icc

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.util.concurrent.Executors

object Storage {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var index: List<FileItem> = emptyList(); private set
    @Volatile var scanning = false; private set
    private var scanGen = 0
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyAll_() = main.post { listeners.toList().forEach { it() } }

    fun folders(c: Context): List<Uri> =
        c.contentResolver.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }.map { it.uri }

    fun addFolder(c: Context, tree: Uri) {
        runCatching { c.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        rescan(c)
    }

    fun removeFolder(c: Context, tree: Uri) {
        runCatching { c.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        rescan(c)
    }

    fun folderRoot(c: Context, tree: Uri): FileItem {
        val docId = DocumentsContract.getTreeDocumentId(tree)
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        var name = docId.substringAfterLast(':').substringAfterLast('/').ifEmpty { docId }
        var mod = 0L
        runCatching {
            c.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use {
                if (it.moveToFirst()) { it.getString(0)?.let { n -> name = n }; mod = it.getLong(1) }
            }
        }
        return FileItem(doc.toString(), name, 0, mod, DocumentsContract.Document.MIME_TYPE_DIR, true)
    }

    /** Lists children of a document inside a granted tree. Runs on caller thread. */
    fun children(c: Context, dirUri: Uri): List<FileItem> {
        val docId = DocumentsContract.getDocumentId(dirUri)
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(dirUri, docId)
        val out = ArrayList<FileItem>()
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        c.contentResolver.query(kids, cols, null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getString(0) ?: continue
                val name = cur.getString(1) ?: continue
                if (name.startsWith(".")) continue
                val mime = cur.getString(2)
                val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                val u = DocumentsContract.buildDocumentUriUsingTree(dirUri, id)
                out += FileItem(u.toString(), name, if (cur.isNull(3)) 0 else cur.getLong(3), if (cur.isNull(4)) 0 else cur.getLong(4), mime, isDir)
            }
        }
        return out
    }

    fun rescan(c: Context) {
        val app = c.applicationContext
        val gen = ++scanGen
        scanning = true
        notifyAll_()
        io.execute {
            val found = ArrayList<FileItem>()
            for (tree in folders(app)) {
                runCatching {
                    val root = folderRoot(app, tree)
                    walk(app, Uri.parse(root.uri), found, 0, gen)
                }
                if (gen != scanGen) return@execute
            }
            index = found
            scanning = false
            notifyAll_()
        }
    }

    private fun walk(c: Context, dir: Uri, out: MutableList<FileItem>, depth: Int, gen: Int) {
        if (depth > 12 || out.size > 30000 || gen != scanGen) return
        val kids = runCatching { children(c, dir) }.getOrDefault(emptyList())
        for (k in kids) {
            if (k.isDir) walk(c, Uri.parse(k.uri), out, depth + 1, gen)
            else if (k.kind != null) out += k
        }
    }

    fun sorted(list: List<FileItem>, sort: Int = Prefs.sort): List<FileItem> {
        val cmp: Comparator<FileItem> = when (sort) {
            1 -> compareByDescending { it.modified }
            2 -> compareByDescending { it.size }
            else -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        return list.sortedWith(compareByDescending<FileItem> { it.isDir }.then(cmp))
    }

    /** Reads display name, size, mime for any content uri. */
    fun describe(c: Context, uri: Uri): FileItem {
        var name: String? = null
        var size = 0L
        var mod = 0L
        runCatching {
            c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                if (cur.moveToFirst()) {
                    cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) }
                    cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cur.isNull(it) }?.let { size = cur.getLong(it) }
                    cur.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED).takeIf { it >= 0 && !cur.isNull(it) }?.let { mod = cur.getLong(it) }
                }
            }
        }
        if (name == null) name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        if (uri.scheme == "file") uri.path?.let { p -> java.io.File(p).let { f -> size = f.length(); mod = f.lastModified() } }
        return FileItem(uri.toString(), name!!, size, mod, runCatching { c.contentResolver.getType(uri) }.getOrNull())
    }
}
