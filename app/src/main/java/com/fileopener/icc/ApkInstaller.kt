package com.fileopener.icc

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Installs an .apk straight from the viewer with the system PackageInstaller (the same "Do you want to install
 * this app?" screen Android always shows). The app must be allowed under "Install unknown apps" once.
 */
object ApkInstaller {
    private val io = Executors.newSingleThreadExecutor()
    private const val ACTION = "com.fileopener.icc.INSTALL_STATUS"

    /** True when Android lets this app install packages; otherwise opens the "Install unknown apps" switch for it. */
    fun ensureAllowed(a: Activity): Boolean {
        if (Build.VERSION.SDK_INT < 26 || a.packageManager.canRequestPackageInstalls()) return true
        Toast.makeText(a, R.string.install_allow, Toast.LENGTH_LONG).show()
        runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))) }
        return false
    }

    fun install(a: Activity, apk: Uri) {
        val app = a.applicationContext
        Toast.makeText(a, R.string.installing, Toast.LENGTH_SHORT).show()
        io.execute {
            var sessionId = -1
            val pi = app.packageManager.packageInstaller
            try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                if (Build.VERSION.SDK_INT >= 26) params.setInstallReason(android.content.pm.PackageManager.INSTALL_REASON_USER)
                sessionId = pi.createSession(params)
                pi.openSession(sessionId).use { s ->
                    val size = runCatching { app.contentResolver.openAssetFileDescriptor(apk, "r")?.use { it.length } }.getOrNull() ?: -1L
                    (app.contentResolver.openInputStream(apk) ?: throw java.io.FileNotFoundException()).use { input ->
                        s.openWrite("base.apk", 0, if (size > 0) size else -1).use { out ->
                            input.copyTo(out, 1 shl 16)
                            s.fsync(out)
                        }
                    }
                    var flags = PendingIntent.FLAG_UPDATE_CURRENT
                    if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
                    val status = PendingIntent.getBroadcast(app, sessionId,
                        Intent(app, InstallReceiver::class.java).setAction(ACTION), flags)
                    s.commit(status.intentSender)
                }
            } catch (t: Throwable) {
                if (sessionId >= 0) runCatching { pi.abandonSession(sessionId) }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(app, app.getString(R.string.install_failed, t.message ?: t.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

/** Receives install progress: shows the system confirm screen, then the result. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = androidx.core.content.IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                runCatching { c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Toast.makeText(c, R.string.installed, Toast.LENGTH_SHORT).show()
            PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(c, R.string.install_cancelled, Toast.LENGTH_SHORT).show()
            else -> {
                val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "code $st"
                Toast.makeText(c, c.getString(R.string.install_failed, msg), Toast.LENGTH_LONG).show()
            }
        }
    }
}
