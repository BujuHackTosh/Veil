package dev.veil.launcher.companion

import dev.veil.launcher.LauncherState
import dev.veil.launcher.data.Tmdb
import dev.veil.launcher.data.WatchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Continue Watching and search for the phone companion. Everything goes through [LauncherState], so the phone
 * and the TV show the same row, use the same tracker (and its request limits) and open the same player.
 */
internal object Watching {
    /** Compose state lives on the main thread; the server's threads wait for it there. */
    private fun <T> onMain(block: () -> T): T = runBlocking(Dispatchers.Main) { block() }

    fun handle(path: String, method: String, b: JSONObject, state: LauncherState): JSONObject = when (path) {
        "/api/cw" -> if (method == "POST") act(b, state) else list(state)
        "/api/search" -> search(b.optString("q"))
        "/api/open" -> open(b, state)
        else -> JSONObject().put("error", "unknown")
    }

    private fun item(i: WatchItem) = JSONObject()
        .put("key", i.key).put("title", i.title).put("movie", i.isMovie)
        .put("line", i.episodeLine)
        .put("left", if (i.upNext) (if (i.isNew) "New episode" else "Up next") else i.remainingLine)
        .put("progress", i.progress.toDouble())
        .put("isNew", i.isNew)
        .put("image", i.thumb ?: i.poster ?: "")

    private fun list(state: LauncherState): JSONObject = onMain {
        // The same throttle as the TV (and SyncCache's): opening the page doesn't cost extra tracker requests.
        state.refreshWatching()
        val arr = JSONArray()
        state.items.forEach { arr.put(item(it)) }
        JSONObject()
            .put("connected", state.connected)
            .put("service", state.service.title)
            .put("player", state.playerTitle(state.player))
            .put("loading", state.loading)
            .put("error", state.error ?: "")
            .put("items", arr)
    }

    private fun act(b: JSONObject, state: LauncherState): JSONObject = onMain {
        val it = state.items.firstOrNull { i -> i.key == b.optString("key") }
            ?: return@onMain JSONObject().put("error", "It's no longer in Continue Watching")
        when (b.optString("do")) {
            "play" -> state.open(it)
            "watched" -> state.markWatched(it)
            "remove" -> state.removeFromRow(it)
            else -> return@onMain JSONObject().put("error", "unknown")
        }
        JSONObject().put("ok", true)
    }

    private fun search(q: String): JSONObject {
        if (q.isBlank()) return JSONObject().put("results", JSONArray())
        val hits = Tmdb.shared.search(q.take(100)) ?: return JSONObject().put("error", "Couldn't reach TMDB")
        val arr = JSONArray()
        hits.forEach {
            arr.put(JSONObject().put("id", it.id).put("movie", it.isMovie).put("title", it.title)
                .put("year", it.year ?: "").put("poster", it.poster ?: "").put("overview", it.overview.take(300)))
        }
        return JSONObject().put("results", arr)
    }

    /** {"id": tmdb id, "movie": bool, "title": "...", "play": bool}: movies can go straight to their streams. */
    private fun open(b: JSONObject, state: LauncherState): JSONObject {
        val movie = b.optBoolean("movie")
        val title = b.optString("title").take(200)
        val imdb = Tmdb.shared.imdbId(movie, b.optInt("id")) ?: return JSONObject().put("error", "No IMDb id for this title, so the player can't open it")
        onMain {
            if (movie && b.optBoolean("play")) state.open(WatchItem(isMovie = true, title = title, traktId = null, imdb = imdb, tmdb = b.optInt("id")))
            else state.openDetails(movie, imdb, title)
        }
        return JSONObject().put("ok", true).put("player", onMain { state.playerTitle(state.player) })
    }
}
