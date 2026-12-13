package dev.veil.launcher.data

import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/**
 * Sign-in to a TMDB account with Veil's TMDB app (TMDB's v3 user authentication):
 *  1. [requestToken]: a short-lived request token from TMDB;
 *  2. the person approves it on themoviedb.org ([approveUrl]), which sends them back to the phone setup page;
 *  3. [finish]: the approved token becomes a session, saved on the TV ([Config.tmdbSession]).
 * Nothing but the token and session id is exchanged; the password never touches Veil.
 */
object TmdbAccount {
    private const val API = "https://api.themoviedb.org/3"

    val isConnected: Boolean get() = Config.tmdbSession != null
    val username: String? get() = Config.tmdbUser

    private fun key() = Config.tmdbKey
    private fun auth(url: String): Pair<String, Map<String, String>> {
        val k = key()
        return if (k.startsWith("eyJ")) url to mapOf("Authorization" to "Bearer $k")
        else (url + (if ('?' in url) "&" else "?") + "api_key=" + k) to emptyMap()
    }

    fun requestToken(): String {
        val (url, headers) = auth("$API/authentication/token/new")
        val (code, text) = Http.call("GET", url, headers)
        if (code != 200) throw IOException("TMDB returned $code")
        return JSONObject(text).getString("request_token")
    }

    /** The page where the person approves Veil; TMDB then redirects to [returnTo]. */
    fun approveUrl(token: String, returnTo: String) =
        "https://www.themoviedb.org/authenticate/$token?redirect_to=" + URLEncoder.encode(returnTo, "UTF-8")

    /** Turns an approved token into a session and saves it with the account's username. */
    fun finish(token: String): Boolean {
        val (url, headers) = auth("$API/authentication/session/new")
        val (code, text) = Http.call(
            "POST", url, headers + ("Content-Type" to "application/json"),
            JSONObject().put("request_token", token).toString(),
        )
        if (code != 200) return false
        val session = JSONObject(text).str("session_id") ?: return false
        val user = runCatching {
            val (u, h) = auth("$API/account?session_id=$session")
            val (c, t) = Http.call("GET", u, h)
            if (c == 200) JSONObject(t).let { it.str("username") ?: it.str("name") } else null
        }.getOrNull()
        Config.setTmdbAccount(session, user)
        return true
    }

    /** Signs out here and ends the session on TMDB too. */
    fun disconnect() {
        val s = Config.tmdbSession ?: return
        Config.setTmdbAccount(null, null)
        runCatching {
            val (url, headers) = auth("$API/authentication/session")
            Http.call("DELETE", url, headers + ("Content-Type" to "application/json"), JSONObject().put("session_id", s).toString())
        }
    }
}
