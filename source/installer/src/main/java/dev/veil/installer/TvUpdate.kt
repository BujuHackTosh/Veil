package dev.veil.installer

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import java.net.HttpURLConnection
import java.net.URL

/**
 * Veil updates for the paired TV, offered on the phone. Each time the companion comes to the front this asks the
 * TV its version (`/api/status`) and GitHub the newest Veil (at most every 15 minutes), and shows a popup while
 * the TV is behind. "Update TV" has the TV fetch and install it, the same as About this TV > Install.
 * Works with any Veil that has the companion (3.1.0 on). Source builds on the TV are never offered updates.
 */
object TvUpdate {
    private const val EVERY = 15 * 60_000L

    class Offer(val version: String, val tvVersion: String, val notes: String)

    var offer by mutableStateOf<Offer?>(null)
    var working by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** The version "Later" was tapped for (until the app's process ends). */
    private var laterFor: String? = null
    private var asking = false

    private fun prefs(c: Context) = c.getSharedPreferences("tv_update", Context.MODE_PRIVATE)

    /** The newest Veil release (tag, notes), from GitHub at most every 15 minutes. */
    private fun latest(c: Context): Pair<String, String>? {
        val p = prefs(c)
        val tag = p.getString("tag", null)
        if (tag != null && System.currentTimeMillis() - p.getLong("checked", 0) < EVERY) return tag to p.getString("notes", "").orEmpty()
        val r = runCatching { Net.latestVeil() }.getOrNull() ?: return tag?.let { it to p.getString("notes", "").orEmpty() }
        p.edit().putString("tag", r.tag).putString("notes", r.notes).putLong("checked", System.currentTimeMillis()).apply()
        return r.tag to r.notes
    }

    /** Calls the companion's `/api/status` on the paired TV (GET, or POST with [body]). */
    private fun status(url: String, token: String, body: JSONObject? = null, readMs: Int = 4_000): JSONObject? = runCatching {
        val c = URL(url + "api/status").openConnection() as HttpURLConnection
        c.connectTimeout = 2_000; c.readTimeout = readMs
        c.setRequestProperty("Authorization", "Bearer $token")
        try {
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            if (c.responseCode != 200) null else JSONObject(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
    }.getOrNull()

    /** When the companion comes to the front (or has just found the TV). */
    fun onOpen(c: Context, scope: CoroutineScope) {
        if (offer != null || asking) return
        val url = CompanionActivity.url(c) ?: return
        val token = CompanionActivity.token(c) ?: return
        asking = true
        scope.launch {
            val found = try { withContext(Dispatchers.IO) {
                val s = status(url, token) ?: return@withContext null
                if (!s.optBoolean("official")) return@withContext null
                val tv = s.optString("version")
                val tvCode = Net.versionCode(tv) ?: return@withContext null
                val (tag, notes) = latest(c) ?: return@withContext null
                val newest = tag.removePrefix("v")
                if ((Net.versionCode(tag) ?: 0) <= tvCode || newest == laterFor) null else Offer(newest, tv, notes)
            } } finally { asking = false }
            if (found != null && offer == null) { error = null; offer = found }
        }
    }

    fun later() { offer?.let { laterFor = it.version }; offer = null }

    /** "Update TV": the TV downloads the update from GitHub and installs it (it may first need to look for it). */
    fun install(c: Context, scope: CoroutineScope) {
        val url = CompanionActivity.url(c) ?: return
        val token = CompanionActivity.token(c) ?: return
        working = true; error = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                fun ready(s: JSONObject?) = s?.optJSONObject("update")?.optBoolean("canInstall") == true
                // The TV looks for updates once a day: if it hasn't seen this one yet, it looks now (in the
                // background, so its answer is read again for a few seconds).
                if (!ready(status(url, token))) {
                    var s = status(url, token, JSONObject().put("do", "check"), 10_000)
                    var tries = 0
                    while (!ready(s) && tries++ < 8) { Thread.sleep(1_500); s = status(url, token) }
                    if (!ready(s)) return@withContext false
                }
                status(url, token, JSONObject().put("do", "install")) != null
            }
            working = false
            if (ok) {
                offer = null
                Toast.makeText(c, "Updating Veil on the TV. The remote reconnects when it's done.", Toast.LENGTH_LONG).show()
            } else error = "The TV couldn't get the update right now. Try again in a minute, or use About this TV in More."
        }
    }
}

/** The TV's update popup; waits while the phone app's own update popup is up. */
@Composable
fun TvUpdateDialog() {
    val o = TvUpdate.offer ?: return
    if (AppUpdate.busy) return
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val busy = TvUpdate.working
    AlertDialog(
        onDismissRequest = { if (!busy) TvUpdate.later() },
        containerColor = Color(0xFF1B1F27),
        title = { Text("Veil ${o.version} for your TV", color = Color(0xFFE8EAED), fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text("Your TV has Veil ${o.tvVersion}.", color = Color(0xFF9AA3AF), fontSize = 14.sp)
                if (o.notes.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text("WHAT'S NEW", color = Color(0xFFD9FF6B), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(o.notes.lines().filter { it.isNotBlank() }.joinToString("\n") { if (it.startsWith("- ")) "• " + it.drop(2) else it },
                        color = Color(0xFFE8EAED), fontSize = 14.sp, lineHeight = 20.sp)
                }
                TvUpdate.error?.let { Spacer(Modifier.height(10.dp)); Text(it, color = Color(0xFFFFC266), fontSize = 14.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { TvUpdate.install(context, scope) }) {
                Text(if (busy) "Starting…" else "Update TV", color = Color(0xFFD9FF6B), fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            if (!busy) TextButton(onClick = { TvUpdate.later() }) { Text("Later", color = Color(0xFF9AA3AF)) }
        },
    )
}
