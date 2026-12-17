package dev.veil.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log
import dev.veil.launcher.data.Config
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Carries Veil's settings across a reinstall (used by the install script when an old Veil, built on
 * another computer, has to be replaced by an official release).
 *
 *  - EXPORT writes them to Veil's own folder on the TV (Android/data/dev.veil.launcher/files/veil-settings.json).
 *  - IMPORT reads them back from a base64 extra, before the new Veil first opens.
 *
 * Only the ADB shell can send these (the receiver needs android.permission.DUMP, which apps can't get).
 * Sign-ins and API keys are never included: no tracker or TMDB tokens, no NextDNS API key. The phone setup
 * (which opens after an import) reconnects those in a minute.
 */
class SettingsTransfer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            when (intent.action) {
                EXPORT -> {
                    val f = File(context.getExternalFilesDir(null), "veil-settings.json")
                    f.writeText(export(context).toString(2))
                    resultData = f.absolutePath
                }
                IMPORT -> {
                    val b64 = intent.getStringExtra("b64") ?: return
                    import(context, JSONObject(String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)))
                    Config.init(context)
                    resultData = "imported"
                }
                // The install script just installed Veil: open the phone setup the next time Veil comes to the front.
                OPEN_SETUP -> {
                    context.getSharedPreferences("config", Context.MODE_PRIVATE).edit().putBoolean("open_setup", true).commit()
                    resultData = "ok"
                }
                // Pairs a computer (or a test) with the phone companion over ADB: the token comes back as the result.
                PAIR_COMPANION -> {
                    dev.veil.launcher.companion.Phones.init(context)
                    val (_, token) = dev.veil.launcher.companion.Phones.add(intent.getStringExtra("name") ?: "Computer")
                    resultData = token
                }
                // The phone setup address while the setup screen is open (the installer shows it as a QR code).
                SETUP_URL -> {
                    resultData = dev.veil.launcher.setup.SetupServer.current?.url ?: return
                }
                else -> return
            }
            resultCode = 1
        }.onFailure { Log.w("VeilSettings", "transfer failed", it); resultCode = 0 }
    }

    internal fun export(context: Context): JSONObject {
        val root = JSONObject().put("veilSettings", 1)
        for (file in FILES) {
            val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
            val o = JSONObject()
            for ((k, v) in prefs.all) {
                if (!keep(file, k)) continue
                val typed = when (v) {
                    is Boolean -> JSONObject().put("b", v)
                    is Int -> JSONObject().put("i", v)
                    is Long -> JSONObject().put("l", v)
                    is Float -> JSONObject().put("f", v.toDouble())
                    is String -> JSONObject().put("s", v)
                    is Set<*> -> JSONObject().put("ss", JSONArray(v.map { it.toString() }))
                    else -> null
                } ?: continue
                o.put(k, typed)
            }
            root.put(file, o)
        }
        // Values built into the old app (keys.properties) aren't in its settings files; carry them over
        // as settings, since an official release has none built in.
        root.optJSONObject("config")?.let { c ->
            if (!c.has("nextdns_profile") && Config.nextDnsProfile.isNotBlank())
                c.put("nextdns_profile", JSONObject().put("s", Config.nextDnsProfile))
        }
        root.optJSONObject("weather")?.let { w ->
            val city = w.optJSONObject("city")
            if (!w.has("override_name") && city != null) {
                w.put("override_name", city)
                w.optJSONObject("lat")?.let { w.put("override_lat", it) }
                w.optJSONObject("lon")?.let { w.put("override_lon", it) }
            }
        }
        return root
    }

    internal fun import(context: Context, root: JSONObject, reopenSetup: Boolean = true) {
        for (file in FILES) {
            val o = root.optJSONObject(file) ?: continue
            val e = context.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            for (k in o.keys()) {
                if (!keep(file, k)) continue
                val t = o.getJSONObject(k)
                when {
                    t.has("b") -> e.putBoolean(k, t.getBoolean("b"))
                    t.has("i") -> e.putInt(k, t.getInt("i"))
                    t.has("l") -> e.putLong(k, t.getLong("l"))
                    t.has("f") -> e.putFloat(k, t.getDouble("f").toFloat())
                    t.has("s") -> e.putString(k, t.getString("s"))
                    t.has("ss") -> t.getJSONArray("ss").let { a -> e.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
                }
            }
            e.commit()
        }
        // Open on the phone setup, with everything already filled in, to reconnect the sign-ins.
        if (reopenSetup) context.getSharedPreferences("config", Context.MODE_PRIVATE).edit().putBoolean("setup_done", false).commit()
    }

    private companion object {
        const val EXPORT = "dev.veil.launcher.EXPORT_SETTINGS"
        const val IMPORT = "dev.veil.launcher.IMPORT_SETTINGS"
        const val SETUP_URL = "dev.veil.launcher.SETUP_URL"
        const val OPEN_SETUP = "dev.veil.launcher.OPEN_SETUP"
        const val PAIR_COMPANION = "dev.veil.launcher.PAIR_COMPANION"
        /** Settings only. Never: auth_* / trakt (sign-in tokens), caches, the photo pool. */
        val FILES = listOf("veil", "config", "viz", "weather", "trakt_app")
        private val SECRET = Regex("token|access|refresh|session|secret|password", RegexOption.IGNORE_CASE)

        fun keep(file: String, key: String): Boolean {
            if (SECRET.containsMatchIn(key)) return false
            if (file == "config" && key in setOf("tmdb_user", "setup_done", "auto_lite")) return false // per-TV / per-account
            if (file == "config" && key.endsWith("_key")) return false // API keys are credentials too: re-entered on the phone
            if (file == "veil" && key.startsWith("update_")) return false // update-check state belongs to the old build
            return true
        }
    }
}
