package dev.veil.launcher.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updating Veil from Veil (official releases only): downloads the release APK from GitHub, checks its
 * SHA-256 against the one GitHub publishes for the file and that it's signed with the same key as this
 * install, then hands it to Android's own installer. Android refuses anything not signed with Veil's
 * release key, and an update keeps every setting, sign-in, the home screen and the screensaver.
 */
object SelfUpdate {
    /** What the update window shows: null = idle. */
    var status by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    /** 0..1 while downloading. */
    var progress by mutableStateOf(0f)
        private set

    /** Android's "install unknown apps" permission for Veil (pre-approved by the install script). */
    fun allowed(context: Context) = context.packageManager.canRequestPackageInstalls()

    /** Opens the screen where it can be allowed. False if this TV has no such screen. */
    fun openPermission(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ); true
    }.getOrDefault(false)

    /** The update window opens clean unless an update is actually running. */
    fun clearIfIdle() { if (!busy) { status = null; progress = 0f } }

    /** Runs the whole update; call off the main thread. */
    fun run(context: Context, apkUrl: String, sha256: String?) {
        if (busy) return
        busy = true; progress = 0f; status = "Downloading…"
        try {
            val apk = File(context.cacheDir, "veil-update.apk")
            download(apkUrl, apk)
            status = "Checking the download…"
            if (sha256 != null && !sha256.equals(hash(apk), ignoreCase = true)) {
                apk.delete(); throw IOException("The download was damaged. Try again")
            }
            if (!sameSigner(context, apk)) {
                apk.delete(); throw IOException("This file isn't signed by Veil, so it wasn't installed")
            }
            status = "Installing…"
            install(context, apk)
        } catch (e: Exception) {
            Log.w(TAG, "update failed", e)
            status = e.message ?: "The update failed. Try again"
            busy = false
        }
    }

    private fun download(url: String, to: File) {
        var c = URL(url).openConnection() as HttpURLConnection
        // GitHub sends release files from another host; follow the redirect (https only).
        repeat(5) {
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "Veil/1.0")
            val code = c.responseCode
            if (code in 300..399) {
                val next = c.getHeaderField("Location") ?: throw IOException("Bad redirect")
                c.disconnect()
                if (!next.startsWith("https://")) throw IOException("Insecure redirect")
                c = URL(next).openConnection() as HttpURLConnection
            } else {
                if (code != 200) throw IOException("GitHub returned $code")
                val total = c.contentLengthLong
                c.inputStream.use { input ->
                    to.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024); var done = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (total > 0) progress = done.toFloat() / total
                        }
                    }
                }
                c.disconnect()
                return
            }
        }
        throw IOException("Too many redirects")
    }

    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { val b = ByteArray(64 * 1024); while (true) { val n = it.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Same package, signed with the same certificate as the Veil that's running. */
    @Suppress("DEPRECATION")
    private fun sameSigner(context: Context, apk: File): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val theirs = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (theirs.packageName != context.packageName) return false
        val mine = pm.getPackageInfo(context.packageName, flags)
        fun certs(i: android.content.pm.PackageInfo) =
            (if (Build.VERSION.SDK_INT >= 28) i.signingInfo?.apkContentsSigners else i.signatures)
                ?.map { it.toByteArray().contentHashCode() }?.toSet().orEmpty()
        val a = certs(mine); val b = certs(theirs)
        return a.isNotEmpty() && a == b
    }

    private fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // Android 12+: no confirmation needed when Veil updates itself (Android decides; it asks if it must).
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("veil.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val pi = PendingIntent.getBroadcast(
                context, 0, Intent(context, Receiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
            )
            s.commit(pi.intentSender)
        }
    }

    /** Android reports the install here: ask the person to confirm if needed, or show what went wrong. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val s = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    status = "Confirm the update on the screen"
                    confirm?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }
                // Arrives after Android restarted Veil, in the new version: nothing to show any more.
                PackageInstaller.STATUS_SUCCESS -> { status = null; busy = false }
                else -> {
                    Log.w(TAG, "install status $s: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    status = if (s == PackageInstaller.STATUS_FAILURE_ABORTED) "The update was cancelled"
                    else "Android couldn't install the update"
                    busy = false
                }
            }
        }
    }

    private const val TAG = "VeilUpdate"

    /**
     * Android stops Veil to replace it and doesn't bring the home screen back by itself. Right after an update
     * Veil installed itself (not adb or the install script), open Home again.
     */
    class Updated : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            val pm = context.packageManager
            val by = runCatching {
                if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(context.packageName).initiatingPackageName
                else @Suppress("DEPRECATION") pm.getInstallerPackageName(context.packageName)
            }.getOrNull()
            Log.i(TAG, "updated (installed by $by)")
            if (by != context.packageName) return
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { Log.w(TAG, "couldn't reopen after the update", it) }
        }
    }
}
