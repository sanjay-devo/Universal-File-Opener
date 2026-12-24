package com.fileopener.icc

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/** All Files Access on Android 11+, READ_EXTERNAL_STORAGE below. */
object Perms {
    fun has(c: Context): Boolean = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else ContextCompat.checkSelfPermission(c, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Shows the explanation dialog and sends the user to the right system screen. */
    fun ask(a: AppCompatActivity, legacy: ActivityResultLauncher<String>, onDeny: () -> Unit = {}) {
        if (has(a)) return
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.perm_title)
            .setMessage(R.string.perm_message)
            .setCancelable(false)
            .setPositiveButton(R.string.allow) { _, _ -> request(a, legacy) }
            .setNegativeButton(R.string.not_now) { _, _ -> onDeny() }
            .show()
    }

    fun request(a: AppCompatActivity, legacy: ActivityResultLauncher<String>) {
        if (Build.VERSION.SDK_INT >= 30) {
            val pkg = Uri.parse("package:${a.packageName}")
            try {
                a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg))
            } catch (_: ActivityNotFoundException) {
                runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
        } else runCatching { legacy.launch(Manifest.permission.READ_EXTERNAL_STORAGE) }
    }
}

/** Builds a uri other apps can read: file:// paths go through FileProvider. */
fun shareableUri(c: Context, f: FileItem): Uri {
    val u = Uri.parse(f.uri)
    if (u.scheme != "file") return u
    return runCatching { FileProvider.getUriForFile(c, "${c.packageName}.files", File(u.path!!)) }.getOrDefault(u)
}

fun shareFile(c: Context, f: FileItem) {
    val u = shareableUri(c, f)
    val send = Intent(Intent.ACTION_SEND).setType(f.mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, u)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(f.name, u)
    runCatching { c.startActivity(Intent.createChooser(send, c.getString(R.string.share)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
}
