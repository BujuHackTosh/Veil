package dev.veil.installer

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Updates for this phone app, from its GitHub release (tag "installer"). Each time the app comes to the front it
 * asks GitHub (at most every 15 minutes) and shows a popup while a newer version exists; "Later" hides it until
 * the app is next started. "Update" downloads the APK (SHA-256 checked) and hands it to Android, which asks to
 * confirm (an app from outside a store can't update itself silently).
 */
object AppUpdate {
    private const val EVERY = 15 * 60_000L

    /** The version "Later" was tapped for (until the app's process ends). */
    var laterFor: String? = null

    /** The newer version to offer (the popup shows while this is set). */
    var offer by mutableStateOf<Net.AppRelease?>(null)
    /** 0..1 while downloading. */
    var progress by mutableStateOf<Float?>(null)
    var error by mutableStateOf<String?>(null)

    private fun prefs(c: Context) = c.getSharedPreferences("app_update", Context.MODE_PRIVATE)
    /** Source builds (versionCode 1) aren't on GitHub: no popups for them. */
    private val official get() = BuildConfig.VERSION_CODE > 1

    private fun save(c: Context, r: Net.AppRelease) = prefs(c).edit().putLong("checked", System.currentTimeMillis())
        .putString("release", JSONObject().put("v", r.version).put("c", r.code).put("n", r.notes)
            .put("u", r.apk.url).put("s", r.apk.sha256 ?: "").put("z", r.apk.size).toString()).apply()

    private fun cached(c: Context): Net.AppRelease? = runCatching {
        val j = JSONObject(prefs(c).getString("release", null) ?: return null)
        Net.AppRelease(j.getString("v"), j.getInt("c"), j.optString("n"),
            Net.Release("installer", j.getString("u"), "veil-installer.apk", j.optString("s").ifEmpty { null }, j.optLong("z")))
    }.getOrNull()

    private var asking by mutableStateOf(false)

    /** When the app comes to the front: offer a newer version (asking GitHub only when the last answer is old). */
    fun onOpen(c: Context, scope: CoroutineScope) {
        if (!official || offer != null || asking) return
        cached(c)?.takeIf { it.code > BuildConfig.VERSION_CODE && it.version != laterFor }?.let { offer = it; return }
        if (System.currentTimeMillis() - prefs(c).getLong("checked", 0) < EVERY) return
        asking = true
        scope.launch {
            val r = try { withContext(Dispatchers.IO) { runCatching { Net.latestApp() }.getOrNull() } } finally { asking = false }
            if (r == null) return@launch
            save(c, r)
            if (r.code > BuildConfig.VERSION_CODE && r.version != laterFor) offer = r
        }
    }

    /** True while the popup is showing or about to: the TV's update popup waits for it. */
    val busy get() = offer != null || asking

    /** "Check app for updates": asks GitHub now and says what it found. */
    fun checkNow(c: Context, scope: CoroutineScope) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Net.latestApp() }.getOrNull() }
            when {
                r == null -> Toast.makeText(c, "Couldn't reach GitHub. Try again in a moment", Toast.LENGTH_SHORT).show()
                r.code > BuildConfig.VERSION_CODE -> { save(c, r); offer = r }
                else -> { save(c, r); Toast.makeText(c, "Veil ${BuildConfig.VERSION_NAME} is the newest version", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    fun install(c: Context, scope: CoroutineScope) {
        val r = offer ?: return
        error = null
        // Android asks once to let Veil install apps (its updates).
        if (!c.packageManager.canRequestPackageInstalls()) {
            runCatching {
                c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            error = "Allow Veil to install apps, then come back and tap Update."
            return
        }
        progress = 0f
        scope.launch {
            val file = File(c.cacheDir, "veil-update.apk")
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    Net.download(r.apk, file) { p -> progress = p }
                    val pi = c.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    val id = pi.createSession(params)
                    pi.openSession(id).use { s ->
                        s.openWrite("veil.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                        val done = PendingIntent.getBroadcast(c, id, Intent(c, UpdateResult::class.java),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                        s.commit(done.intentSender)
                    }
                    true
                }.onFailure { Trace.error("app update failed", it); error = it.message ?: "The update failed. Try again." }.getOrDefault(false)
            }
            progress = null
            if (ok) offer = null
        }
    }

    /** Android's answer: ask the person to confirm, or say why it failed. */
    class UpdateResult : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> Unit // Android restarts the app as the new version
                else -> {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    Trace.add("app update not installed: $msg")
                    Toast.makeText(context, "The update wasn't installed", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

/** The popup, shown over the companion or the installer when a newer app version is out. */
@Composable
fun AppUpdateDialog() {
    val r = AppUpdate.offer ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val p = AppUpdate.progress
    AlertDialog(
        onDismissRequest = { if (p == null) { AppUpdate.laterFor = r.version; AppUpdate.offer = null } },
        containerColor = Color(0xFF1B1F27),
        title = { Text("Veil phone app ${r.version} is available",color = Color(0xFFE8EAED), fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text("You have ${BuildConfig.VERSION_NAME}.", color = Color(0xFF9AA3AF), fontSize = 14.sp)
                if (r.notes.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text("WHAT'S NEW", color = Color(0xFFD9FF6B), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(r.notes.lines().joinToString("\n") { if (it.startsWith("- ")) "• " + it.drop(2) else it },
                        color = Color(0xFFE8EAED), fontSize = 14.sp, lineHeight = 20.sp)
                }
                AppUpdate.error?.let { Spacer(Modifier.height(10.dp)); Text(it, color = Color(0xFFFFC266), fontSize = 14.sp) }
                if (p != null) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(), color = Color(0xFFD9FF6B), trackColor = Color(0xFF2A303A))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = p == null, onClick = { AppUpdate.install(context, scope) }) {
                Text(if (p == null) "Update" else "Downloading…", color = Color(0xFFD9FF6B), fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            if (p == null) TextButton(onClick = { AppUpdate.laterFor = r.version; AppUpdate.offer = null }) { Text("Later", color = Color(0xFF9AA3AF)) }
        },
    )
}
