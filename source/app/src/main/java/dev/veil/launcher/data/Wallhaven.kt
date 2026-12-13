package dev.veil.launcher.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Photos for Veil Ambient from wallhaven.cc (public API, no key, 45 requests a minute).
 *
 * Wallhaven is mostly digital art, game art and anime, even in its "General" category, so every picture is
 * checked by its tags before it's used: it must carry a photography tag and none of the art / games /
 * fiction / film tags. Verdicts are remembered, so each picture is only checked once. Search: SFW only,
 * General only, 16:9 or 16:10, at least 2560x1440 (cropped to the screen when shown).
 *
 * Once a day [THEMES_PER_DAY] themes from [THEMES] are searched (the next ones in a shuffled order), each one
 * page deeper than last time; up to [CHECKS_PER_THEME] new pictures are checked per theme (1.5 s apart). The
 * pool keeps the last [POOL_MAX] photos; photos and themes repeat only after the whole list has come round.
 */
internal class Wallhaven(context: Context) {
    private val prefs = context.getSharedPreferences("wallhaven", Context.MODE_PRIVATE)

    fun photos(): List<String> {
        if (prefs.getInt("themes_version", 0) != THEMES_VERSION) return emptyList() // from an older theme list
        val arr = runCatching { JSONArray(prefs.getString("pool", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.str("url") }
    }

    /** Fills the pool if it's empty or a day old. Safe to call often; the work runs at most once a day. */
    suspend fun refresh(onUpdate: (List<String>) -> Unit = {}) {
        // New theme list: start a fresh pool from it (old verdicts are still valid and kept).
        if (prefs.getInt("themes_version", 0) != THEMES_VERSION) {
            prefs.edit().remove("pool").remove("order").remove("order_at").remove("refreshed").remove("attempt")
                .putInt("themes_version", THEMES_VERSION).apply()
            onUpdate(emptyList())
        }
        val now = System.currentTimeMillis()
        val pool = loadPool()
        if (pool.size >= MIN_POOL && now - prefs.getLong("refreshed", 0) < DAY) return
        if (now - prefs.getLong("attempt", 0) < RETRY_AFTER) return
        prefs.edit().putLong("attempt", now).apply()

        val verdicts = loadVerdicts()
        val themes = nextThemes(THEMES_PER_DAY)
        var added = 0
        for (theme in themes) {
            // Each day goes one step deeper into a theme's results (most-favourited first), so the same
            // pictures aren't fetched again; pages already fully known cost one request.
            var page = prefs.getInt("page_$theme", 1)
            var checked = 0
            var pages = 0
            while (checked < CHECKS_PER_THEME && pages < PAGES_PER_THEME) {
                val results = try { search(theme, page) } catch (e: Exception) { Log.w(TAG, "search failed: $e"); break }
                pages++
                page = if (results.size < 24) 1 else page + 1 // the end of a theme: start over
                for (r in results) {
                    val id = r.str("id") ?: continue
                    val url = r.str("path") ?: continue
                    if (id in verdicts) continue
                    // Huge files (mostly PNGs) take long to load on the TV; plenty of good JPEGs to choose from.
                    if (r.optLong("file_size") > MAX_BYTES || r.str("file_type") == "image/png") { verdicts[id] = false; continue }
                    delay(PACE)
                    val tags = runCatching { tags(id) }.getOrNull() ?: continue
                    checked++
                    val good = isPhoto(tags)
                    verdicts[id] = good
                    if (good && pool.none { it.first == id }) { pool.add(id to url); added++ }
                }
                if (page == 1) break
                delay(PACE)
            }
            prefs.edit().putInt("page_$theme", page).apply()
            // Saved after every theme, so the first photos show within a minute on a fresh install.
            while (pool.size > POOL_MAX) pool.removeAt(0)
            savePool(pool)
            saveVerdicts(verdicts)
            onUpdate(pool.map { it.second })
        }
        if (added > 0 || pool.size >= MIN_POOL) prefs.edit().putLong("refreshed", now).apply()
        Log.i(TAG, "searched ${themes.joinToString()}: +$added photos, pool ${pool.size}")
    }

    private fun search(q: String, page: Int): List<JSONObject> {
        val url = "$API/search?q=" + URLEncoder.encode("$q $EXCLUDE", "UTF-8") +
            "&categories=100&purity=100&ratios=16x9,16x10&atleast=2560x1440&sorting=favorites&page=$page"
        val (code, text) = Http.call("GET", url)
        if (code != 200) throw java.io.IOException("Wallhaven search HTTP $code")
        val arr = JSONObject(text).optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    /** (name, category) of each tag. */
    private fun tags(id: String): List<Pair<String, String>> {
        val (code, text) = Http.call("GET", "$API/w/$id")
        if (code != 200) throw java.io.IOException("Wallhaven HTTP $code")
        val arr = JSONObject(text).obj("data")?.optJSONArray("tags") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { k ->
            val t = arr.optJSONObject(k) ?: return@mapNotNull null
            (t.str("name") ?: return@mapNotNull null).lowercase() to t.str("category").orEmpty()
        }
    }

    private fun nextThemes(n: Int): List<String> {
        var order = prefs.getString("order", null)?.split('|')?.filter { it in THEMES }.orEmpty()
        var at = prefs.getInt("order_at", 0)
        if (order.size != THEMES.size || at >= order.size) { order = THEMES.shuffled(); at = 0 }
        val picked = order.drop(at).take(n)
        prefs.edit().putString("order", order.joinToString("|")).putInt("order_at", at + picked.size).apply()
        return picked
    }

    private fun loadPool(): MutableList<Pair<String, String>> {
        val arr = runCatching { JSONArray(prefs.getString("pool", "[]")) }.getOrNull() ?: JSONArray()
        return (0 until arr.length()).mapNotNull { k ->
            val o = arr.optJSONObject(k) ?: return@mapNotNull null
            (o.str("id") ?: return@mapNotNull null) to (o.str("url") ?: return@mapNotNull null)
        }.toMutableList()
    }

    private fun savePool(pool: List<Pair<String, String>>) {
        val arr = JSONArray()
        pool.forEach { (id, url) -> arr.put(JSONObject().put("id", id).put("url", url)) }
        prefs.edit().putString("pool", arr.toString()).apply()
    }

    /** id → whether it passed. Kept in insertion order; the oldest are forgotten past [VERDICTS_MAX]. */
    private fun loadVerdicts(): LinkedHashMap<String, Boolean> {
        val map = LinkedHashMap<String, Boolean>()
        prefs.getString("verdicts", "")!!.split(',').forEach { e ->
            if (e.length > 1) map[e.substring(1)] = e[0] == '+'
        }
        return map
    }

    private fun saveVerdicts(map: LinkedHashMap<String, Boolean>) {
        val entries = map.entries.toList().takeLast(VERDICTS_MAX)
        prefs.edit().putString("verdicts", entries.joinToString(",") { (if (it.value) "+" else "-") + it.key }).apply()
    }

    companion object {
        private const val TAG = "VeilAmbient"
        private const val API = "https://wallhaven.cc/api/v1"
        private const val DAY = 86_400_000L
        private const val RETRY_AFTER = 30 * 60_000L
        private const val PACE = 1_500L            // stays under 45 requests a minute
        private const val MAX_BYTES = 9_000_000L
        private const val MIN_POOL = 30
        private const val POOL_MAX = 1_000
        private const val VERDICTS_MAX = 10_000
        /** About 8 x 40 checks ≈ 8 minutes in the background once a day, ~half of which pass. */
        private const val THEMES_PER_DAY = 8
        private const val CHECKS_PER_THEME = 40
        private const val PAGES_PER_THEME = 4
        private const val THEMES_VERSION = 2

        /** Excluded right in the search, so fewer results need checking (the tag check below is what decides). */
        private const val EXCLUDE = "-\"digital art\" -artwork -CGI -\"video games\" -\"fantasy art\" -illustration"

        /** Dramatic landscapes and nature: the "seriously cool" kind of view. */
        val THEMES = listOf(
            // Places known for big scenery
            "Iceland", "Dolomites", "Patagonia", "Faroe Islands", "Swiss Alps", "Scotland",
            "Yosemite National Park", "Banff National Park", "New Zealand", "Torres del Paine", "Himalayas",
            "Antarctica", "Greenland", "Alaska", "Canada", "Utah", "Arizona", "Hawaii",
            // Weather, sky and fire
            "storm clouds", "lightning", "thunderstorm", "tornado", "supercell", "volcano", "lava", "aurorae",
            "Milky Way", "starry night", "sunset", "sunrise",
            // Landforms and water
            "mountains", "snowy peak", "glacier", "iceberg", "fjord", "cliff", "canyon", "waterfall", "waves",
            "sea", "desert", "dunes", "forest", "mist", "landscape", "nature", "long exposure", "reflection",
        )

        /** Tag categories and names that mean "not a real photo" (or the posed / wallpaper look). */
        private val BAD_CATEGORIES = setOf(
            "Digital", "Art & Design", "Games", "Fictional Characters", "Anime & Manga", "Movies", "Television",
            "Entertainment", "Companies & Logos", "Traditional",
            // Landscapes and nature only: no cars, planes, ships or weapons as the subject.
            "Cars & Motorcycles", "Vehicles", "Aircraft", "Ships", "Military & Weapons", "Spacecrafts",
        )
        private val BAD_NAMES = setOf(
            "digital art", "artwork", "cgi", "render", "rendering", "3d", "3d render", "blender", "unreal engine",
            "illustration", "photo manipulation", "photoshopped", "photoshop", "fantasy art", "concept art",
            "ai art", "ai generated", "stable diffusion", "midjourney", "video games", "video game art", "fan art",
            "text", "logo", "watermarked", "minimalism", "vector", "drawing", "painting", "collage", "screen shot",
            "signature", "cosplay", "model", "women", "anime", "cartoon", "abstract", "pattern", "typography",
        )

        /** A real photograph: tagged as photography, with nothing that says art, games or fiction. */
        fun isPhoto(tags: List<Pair<String, String>>): Boolean =
            tags.any { it.second == "Photography" } &&
                tags.none { it.second in BAD_CATEGORIES } &&
                tags.none { it.first in BAD_NAMES }
    }
}
