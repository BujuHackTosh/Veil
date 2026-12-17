package dev.veil.launcher.companion

import dev.veil.launcher.LauncherState
import dev.veil.launcher.data.Http
import dev.veil.launcher.data.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * "Share to TV": a link shared from the phone (IMDb, TMDB, Trakt or Letterboxd, as found in the shared text)
 * becomes a movie or show, opened on its page in the chosen player. Only public lookups: TMDB, Trakt's
 * public API, and the Letterboxd film page itself (which links to TMDB).
 */
internal object Share {
    private data class Title(val isMovie: Boolean, val imdb: String, val name: String)

    private val URL = Regex("""https?://[^\s<>"']+""")
    private val IMDB = Regex("""imdb\.com/(?:[a-z]{2}/)?title/(tt\d+)""")
    private val TMDB = Regex("""themoviedb\.org/(movie|tv)/(\d+)""")
    private val TRAKT = Regex("""trakt\.tv/(movies|shows)/([A-Za-z0-9-]+)""")
    private val LETTERBOXD = Regex("""(?:letterboxd\.com/(?:[^/]+/)?film/[A-Za-z0-9-]+|boxd\.it/[A-Za-z0-9]+)""")

    fun handle(text: String, state: LauncherState): JSONObject {
        val links = URL.findAll(text.take(2000)).map { it.value }.toList().ifEmpty { listOf(text.trim()) }
        val found = links.firstNotNullOfOrNull { runCatching { resolve(it, state) }.getOrNull() }
            ?: return JSONObject().put("error", "That isn't an IMDb, TMDB, Trakt or Letterboxd link to a movie or show")
        runBlocking(Dispatchers.Main) { state.openDetails(found.isMovie, found.imdb, found.name) }
        return JSONObject().put("ok", true).put("title", found.name)
            .put("player", runBlocking(Dispatchers.Main) { state.playerTitle(state.player) })
    }

    private fun resolve(link: String, state: LauncherState): Title? {
        val tmdb = Tmdb.shared
        IMDB.find(link)?.let { m ->
            val imdb = m.groupValues[1]
            for (movie in listOf(true, false)) {
                val id = tmdb.find(movie, imdb, null) ?: continue
                return Title(movie, imdb, tmdb.title(movie, id) ?: imdb)
            }
            return null
        }
        TMDB.find(link)?.let { m -> return fromTmdb(m.groupValues[1] == "movie", m.groupValues[2].toInt()) }
        TRAKT.find(link)?.let { m ->
            val movie = m.groupValues[1] == "movies"
            val (code, body) = Http.call(
                "GET", "https://api.trakt.tv/${m.groupValues[1]}/${m.groupValues[2]}",
                mapOf("trakt-api-version" to "2", "trakt-api-key" to state.trakt.clientId),
            )
            if (code != 200) return null
            val j = JSONObject(body)
            val ids = j.optJSONObject("ids") ?: return null
            val name = j.optString("title")
            ids.optString("imdb").takeIf { it.startsWith("tt") }?.let { return Title(movie, it, name) }
            return ids.optInt("tmdb").takeIf { it > 0 }?.let { fromTmdb(movie, it) }
        }
        if (LETTERBOXD.containsMatchIn(link)) {
            // The film page (boxd.it links redirect to it) links to TMDB and IMDb. Only Letterboxd itself is
            // fetched, over HTTPS, rebuilt from the parts we checked: never whatever host the link names.
            val u = runCatching { java.net.URI(if (link.startsWith("http")) link else "https://$link") }.getOrNull() ?: return null
            val host = u.host?.lowercase() ?: return null
            if (host !in setOf("letterboxd.com", "www.letterboxd.com", "boxd.it")) return null
            val path = u.rawPath.orEmpty()
            if (!Regex("""^/[A-Za-z0-9/_-]*$""").matches(path) || path.length > 200) return null
            val (code, html) = Http.call("GET", "https://$host$path")
            if (code != 200) return null
            TMDB.find(html)?.let { m -> return fromTmdb(m.groupValues[1] == "movie", m.groupValues[2].toInt()) }
            IMDB.find(html)?.let { m -> return resolve("https://www.imdb.com/title/${m.groupValues[1]}/", state) }
        }
        return null
    }

    private fun fromTmdb(movie: Boolean, id: Int): Title? {
        val imdb = Tmdb.shared.imdbId(movie, id) ?: return null
        return Title(movie, imdb, Tmdb.shared.title(movie, id) ?: imdb)
    }
}
