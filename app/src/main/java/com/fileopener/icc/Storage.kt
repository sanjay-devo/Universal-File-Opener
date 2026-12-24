package com.fileopener.icc

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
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

    /** Device storage root, available when All Files Access is granted. */
    fun deviceRoot(c: Context): FileItem? {
        if (!Perms.has(c)) return null
        val dir = runCatching { android.os.Environment.getExternalStorageDirectory() }.getOrNull() ?: return null
        if (!dir.canRead()) return null
        return FileItem(Uri.fromFile(dir).toString(), c.getString(R.string.internal_storage), 0, dir.lastModified(), DocumentsContract.Document.MIME_TYPE_DIR, true)
    }

    /** Roots shown at the top of Browse: internal storage (with permission) and any SAF folders. */
    fun roots(c: Context): List<FileItem> =
        listOfNotNull(deviceRoot(c)) + folders(c).mapNotNull { runCatching { folderRoot(c, it) }.getOrNull() }

    fun mimeOf(name: String): String? = MimeTypeMap.getSingleton().getMimeTypeFromExtension(Kind.ext(name))

    fun fromFile(f: File): FileItem =
        FileItem(Uri.fromFile(f).toString(), f.name, if (f.isDirectory) 0 else f.length(), f.lastModified(),
            if (f.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else mimeOf(f.name), f.isDirectory)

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
        if (dirUri.scheme == "file") {
            val dir = File(dirUri.path ?: return emptyList())
            return dir.listFiles()?.filter { !it.name.startsWith(".") }?.map { fromFile(it) } ?: emptyList()
        }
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

    // ---- Live updates: new, changed or deleted files show up right away, no full rescan. ----
    private val watchers = ArrayList<android.os.FileObserver>()
    private var mediaObserver: android.database.ContentObserver? = null
    @Volatile private var lastQuick = 0L
    private val quickRunnable = Runnable { quickRefresh() }
    private var appCtx: Context? = null

    /** Starts watching common folders (FileObserver, instant) and the media database (ContentObserver). */
    fun startWatching(c: Context) {
        val app = c.applicationContext
        appCtx = app
        if (!Perms.has(app)) return
        if (mediaObserver == null) {
            mediaObserver = object : android.database.ContentObserver(main) {
                override fun onChange(selfChange: Boolean) { scheduleQuick(120) }
            }.also {
                runCatching { app.contentResolver.registerContentObserver(android.provider.MediaStore.Files.getContentUri("external"), true, it) }
            }
        }
        if (watchers.isEmpty()) {
            val root = runCatching { android.os.Environment.getExternalStorageDirectory() }.getOrNull() ?: return
            val dirs = listOf("", "Download", "Downloads", "Documents", "DCIM", "DCIM/Camera", "DCIM/Screenshots", "Pictures", "Pictures/Screenshots",
                "Movies", "Music", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents", "Bluetooth", "Telegram/Telegram Documents")
            val mask = android.os.FileObserver.CREATE or android.os.FileObserver.CLOSE_WRITE or android.os.FileObserver.MOVED_TO or
                android.os.FileObserver.DELETE or android.os.FileObserver.MOVED_FROM
            for (d in dirs) {
                val dir = if (d.isEmpty()) root else File(root, d)
                if (!dir.isDirectory) continue
                @Suppress("DEPRECATION")
                val o = object : android.os.FileObserver(dir.path, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path == null || path.startsWith(".")) return
                        val f = File(dir, path)
                        io.execute { applyChange(f, event and (DELETE or MOVED_FROM) != 0) }
                    }
                }
                o.startWatching(); watchers += o
            }
        }
    }

    private fun scheduleQuick(delay: Long) { main.removeCallbacks(quickRunnable); main.postDelayed(quickRunnable, delay) }

    /** One file was created, written, moved or deleted in a watched folder. */
    private fun applyChange(f: File, gone: Boolean) {
        if (scanning) return
        val uri = Uri.fromFile(f).toString()
        val cur = index
        val rest = cur.filter { it.uri != uri }
        val next = if (gone || !f.exists() || f.isDirectory) rest else rest + fromFile(f)
        if (next.size == cur.size && gone) return
        index = next
        notifyAll_()
    }

    /**
     * Fast refresh: asks the media database for files changed since the last check and drops files that
     * no longer exist. Runs in milliseconds, so it is called on every resume and pull-to-refresh.
     */
    fun quickRefresh(c: Context? = appCtx) {
        val app = c?.applicationContext ?: return
        if (scanning || !Perms.has(app)) return
        io.execute {
            val since = lastQuick
            val now = System.currentTimeMillis()
            val found = HashMap<String, FileItem>()
            runCatching {
                @Suppress("DEPRECATION")
                val cols = arrayOf(android.provider.MediaStore.MediaColumns.DATA)
                val sel = "${android.provider.MediaStore.MediaColumns.DATE_MODIFIED} >= ?"
                app.contentResolver.query(android.provider.MediaStore.Files.getContentUri("external"), cols, sel,
                    arrayOf(((if (since == 0L) now - 86_400_000L else since - 5_000L) / 1000).toString()), null)?.use { cur ->
                    while (cur.moveToNext()) {
                        val p = cur.getString(0) ?: continue
                        val f = File(p)
                        if (!f.isFile || f.name.startsWith(".") || p.contains("/.") || p.contains("/Android/data/") || p.contains("/Android/obb/")) continue
                        val item = fromFile(f); found[item.uri] = item
                    }
                }
            }
            lastQuick = now
            val cur = index
            val kept = cur.filter { it.uri !in found && (!it.uri.startsWith("file:") || File(Uri.parse(it.uri).path ?: "").exists()) }
            val next = kept + found.values
            if (next.size != cur.size || found.isNotEmpty()) { index = next; notifyAll_() }
        }
    }

    fun rescan(c: Context) {
        val app = c.applicationContext
        val gen = ++scanGen
        scanning = true
        notifyAll_()
        io.execute {
            val found = ArrayList<FileItem>()
            deviceRoot(app)?.let { root ->
                runCatching { walkFiles(File(Uri.parse(root.uri).path!!), found, 0, gen) }
            }
            if (gen != scanGen) return@execute
            for (tree in folders(app)) {
                runCatching {
                    val root = folderRoot(app, tree)
                    walk(app, Uri.parse(root.uri), found, 0, gen)
                }
                if (gen != scanGen) return@execute
            }
            index = found
            lastQuick = System.currentTimeMillis()
            scanning = false
            notifyAll_()
        }
    }

    private fun walk(c: Context, dir: Uri, out: MutableList<FileItem>, depth: Int, gen: Int) {
        if (depth > 12 || out.size > 30000 || gen != scanGen) return
        val kids = runCatching { children(c, dir) }.getOrDefault(emptyList())
        for (k in kids) {
            if (k.isDir) walk(c, Uri.parse(k.uri), out, depth + 1, gen)
            else out += k
        }
    }

    private fun walkFiles(dir: File, out: MutableList<FileItem>, depth: Int, gen: Int) {
        if (depth > 14 || out.size > 50000 || gen != scanGen) return
        val kids = dir.listFiles() ?: return
        for (f in kids) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) {
                if (depth == 0 && f.name == "Android") continue // app-private data, not user files
                walkFiles(f, out, depth + 1, gen)
            } else out += fromFile(f)
        }
    }

    fun sorted(list: List<FileItem>, sort: Int = Prefs.sort): List<FileItem> {
        val byName = compareBy<FileItem, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val cmp: Comparator<FileItem> = when (sort) {
            1 -> compareByDescending { it.modified }
            2 -> compareByDescending { it.size }
            3 -> byName.reversed()
            4 -> compareBy { it.modified }
            5 -> compareBy { it.size }
            6 -> compareBy<FileItem> { it.category.ordinal }.thenBy { Kind.ext(it.name) }.then(byName)
            else -> byName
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
        val type = runCatching { c.contentResolver.getType(uri) }.getOrNull() ?: mimeOf(name!!)
        return FileItem(uri.toString(), name!!, size, mod, type)
    }

    /**
     * Checks whether a saved file is still there and readable, and returns it with fresh size/date and its [FileState].
     * Runs on the caller thread (does I/O).
     */
    private val localAuthorities = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents",
        "com.android.providers.media.documents", "media", "downloads")

    fun check(c: Context, f: FileItem): FileItem {
        val uri = runCatching { Uri.parse(f.uri) }.getOrNull() ?: return f.copy(state = FileState.DELETED)
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return f.copy(state = FileState.DELETED))
            return when {
                !file.exists() -> f.copy(state = FileState.DELETED)
                !file.canRead() -> f.copy(state = FileState.NO_ACCESS)
                else -> f.copy(size = file.length(), modified = file.lastModified(), state = FileState.OK)
            }
        }
        var size = f.size; var mod = f.modified
        val rowFound = try {
            c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                if (!cur.moveToFirst()) return@use false
                cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cur.isNull(it) }?.let { size = cur.getLong(it) }
                cur.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED).takeIf { it >= 0 && !cur.isNull(it) }?.let { if (cur.getLong(it) > 0) mod = cur.getLong(it) }
                true
            } ?: false
        } catch (e: SecurityException) {
            return f.copy(state = FileState.NO_ACCESS)
        } catch (e: Exception) {
            false
        }
        // A cloud provider's row is enough; opening it could start a download.
        if (rowFound && uri.authority !in localAuthorities) return f.copy(size = size, modified = mod, state = FileState.OK)
        // The row can outlive the bytes (or a provider may not answer queries): opening is the real test.
        val state = try {
            c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { FileState.OK } ?: FileState.DELETED
        } catch (e: SecurityException) {
            FileState.NO_ACCESS
        } catch (e: java.io.FileNotFoundException) {
            if (rowFound && e.message?.contains("denied", true) == true) FileState.NO_ACCESS else FileState.DELETED
        } catch (e: Exception) {
            if (rowFound) FileState.OK else FileState.DELETED
        }
        return f.copy(size = size, modified = mod, state = state)
    }

    /** Checks a list of saved files off the main thread and hands the result back on it. */
    fun checkAll(c: Context, list: List<FileItem>, done: (List<FileItem>) -> Unit) {
        val app = c.applicationContext
        Executors.newSingleThreadExecutor().also { ex ->
            ex.execute {
                val out = list.map { runCatching { check(app, it) }.getOrDefault(it) }
                main.post { done(out) }
                ex.shutdown()
            }
        }
    }
}
