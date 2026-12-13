package dev.veil.launcher.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.veil.launcher.BuildConfig

/**
 * Keys and device settings stored on the TV (set from the phone setup page), falling back to the values
 * built into the app. Official releases are built without personal keys, so everything a person brings
 * (their NextDNS profile, their own TMDB key) lives here and survives updates. Builds made with a
 * keys.properties keep working as before: those values are simply the defaults.
 *
 * Initialised once in [dev.veil.launcher.VeilApplication], before any activity, dream or receiver runs.
 */
object Config {
    private lateinit var prefs: SharedPreferences

    /** True once after the install script asked for the phone setup (OPEN_SETUP); clears itself. */
    fun takeSetupRequest(): Boolean {
        if (!::prefs.isInitialized || !prefs.getBoolean("open_setup", false)) return false
        prefs.edit().remove("open_setup").commit()
        return true
    }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("config", Context.MODE_PRIVATE)
        graphics = prefs.getString("graphics", "auto") ?: "auto"
        autoLite = prefs.getBoolean("auto_lite", false)
        nextDnsVersion++
        // Installs from before the phone setup existed are already set up: don't greet them with it.
        if (!prefs.contains("setup_done") && context.getSharedPreferences("veil", Context.MODE_PRIVATE).all.isNotEmpty())
            setSetupDone()
    }

    /** A value saved on the TV (even an empty one, which means "cleared"), else the built-in one. */
    private fun get(key: String, built: String): String =
        if (prefs.contains(key)) prefs.getString(key, "").orEmpty().trim() else built.trim()

    private fun put(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value.trim()) }.apply()
    }

    // ---- TMDB (artwork): Veil's shared app key unless the person pasted their own ----
    val tmdbKey: String get() = get("tmdb_key", BuildConfig.TMDB_KEY)
    val usingOwnTmdbKey: Boolean get() = prefs.contains("tmdb_key") && tmdbKey.isNotEmpty()
    fun setTmdbKey(key: String?) = put("tmdb_key", key?.takeIf { it.isNotBlank() })

    // ---- NextDNS (ad blocking with a counter); without it ad blocking uses AdGuard DNS ----
    val nextDnsProfile: String get() = get("nextdns_profile", BuildConfig.NEXTDNS_PROFILE)
    val nextDnsApiKey: String get() = get("nextdns_key", BuildConfig.NEXTDNS_API_KEY)
    /** Bumped when NextDNS changes, so Compose state that depends on it can refresh. */
    var nextDnsVersion by mutableStateOf(0)
        private set

    fun setNextDns(profile: String, apiKey: String) {
        prefs.edit().putString("nextdns_profile", profile.trim()).putString("nextdns_key", apiKey.trim()).apply()
        nextDnsVersion++
    }

    /** Back to AdGuard DNS (also hides a NextDNS profile that was built in). */
    fun clearNextDns() {
        prefs.edit().putString("nextdns_profile", "").putString("nextdns_key", "").apply()
        nextDnsVersion++
    }

    // ---- Graphics: "auto" measures the TV on first run; "full" / "lite" are the person's choice ----
    var graphics by mutableStateOf("auto")
        private set
    /** What the first-run measurement decided (only used in "auto"). */
    var autoLite by mutableStateOf(false)
        private set
    val measured: Boolean get() = prefs.contains("auto_lite")

    /** Lighter graphics: smaller visualizer buffer, still Home backdrop. */
    val lite: Boolean
        get() = when (graphics) {
            "lite" -> true
            "full" -> false
            else -> BuildConfig.LITE_MODE || autoLite
        }

    fun chooseGraphics(mode: String) {
        graphics = mode
        prefs.edit().putString("graphics", mode).apply()
    }

    fun saveAutoLite(on: Boolean) {
        autoLite = on
        prefs.edit().putBoolean("auto_lite", on).apply()
    }

    // ---- TMDB account (signed in from the phone setup page) ----
    val tmdbSession: String? get() = prefs.getString("tmdb_session", null)
    val tmdbUser: String? get() = prefs.getString("tmdb_user", null)
    fun setTmdbAccount(session: String?, user: String?) {
        prefs.edit().apply {
            if (session == null) remove("tmdb_session").remove("tmdb_user")
            else putString("tmdb_session", session).putString("tmdb_user", user)
        }.apply()
    }

    // ---- First-run setup ----
    /** True once the person finished (or skipped) setup. Existing installs count as set up already. */
    val setupDone: Boolean get() = prefs.getBoolean("setup_done", false)
    fun setSetupDone() = prefs.edit().putBoolean("setup_done", true).apply()
}
