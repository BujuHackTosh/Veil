package dev.veil.launcher.setup

import dev.veil.launcher.data.Http
import org.json.JSONObject

/** Live checks for what the person types on the phone setup page, so mistakes show up right there. */
internal object Checks {
    enum class NextDns { OK, BAD_KEY, BAD_PROFILE, OFFLINE }

    /** The NextDNS profiles this API key can see: (id, name). Null if the key is wrong or NextDNS is unreachable. */
    fun nextDnsProfiles(apiKey: String): List<Pair<String, String>>? {
        val (code, text) = runCatching {
            Http.call("GET", "https://api.nextdns.io/profiles", mapOf("X-Api-Key" to apiKey))
        }.getOrNull() ?: return null
        if (code != 200) return null
        val arr = runCatching { JSONObject(text).optJSONArray("data") }.getOrNull() ?: return null
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            o.optString("id") to o.optString("name", o.optString("id"))
        }
    }

    fun nextDns(profile: String, apiKey: String): NextDns {
        if (apiKey.isBlank()) return NextDns.BAD_KEY
        val (code, text) = runCatching {
            Http.call("GET", "https://api.nextdns.io/profiles", mapOf("X-Api-Key" to apiKey))
        }.getOrNull() ?: return NextDns.OFFLINE
        if (code == 401 || code == 403) return NextDns.BAD_KEY
        if (code != 200) return NextDns.OFFLINE
        val ids = runCatching {
            val arr = JSONObject(text).getJSONArray("data")
            (0 until arr.length()).map { arr.getJSONObject(it).optString("id") }
        }.getOrDefault(emptyList())
        return if (profile in ids) NextDns.OK else NextDns.BAD_PROFILE
    }

    fun tmdbKey(key: String): Boolean {
        val v4 = key.startsWith("eyJ")
        val url = "https://api.themoviedb.org/3/configuration" + if (v4) "" else "?api_key=$key"
        val headers = if (v4) mapOf("Authorization" to "Bearer $key") else emptyMap()
        return runCatching { Http.call("GET", url, headers).first == 200 }.getOrDefault(false)
    }
}
