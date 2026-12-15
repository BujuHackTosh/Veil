package dev.veil.launcher.data

import dev.veil.launcher.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * "Is there a newer Veil on GitHub?" One unauthenticated request to GitHub's public API; no account, ID or
 * device info is sent.
 *  - Official releases ask for the newest GitHub Release, betas included (and can install it, see [SelfUpdate]).
 *  - Builds made from source ask for the latest commit that changed source/ (README or website edits
 *    don't count), and are updated by rebuilding (AGENT_INSTALL.md).
 */
object UpdateCheck {
    const val REPO = "trbrnt/Veil"

    /**
     * [id]: release tag or commit sha. [code]: the release's versionCode (0 for commits).
     * [apk]/[sha256]: the release file and its checksum, for [SelfUpdate]. [notes]: what's new (releases only).
     */
    data class Update(
        val id: String, val time: Long, val title: String,
        val code: Int = 0, val apk: String? = null, val sha256: String? = null, val notes: String = "",
    )

    /**
     * The release notes as written for people: the text before the "Install or update" link and the SHA-256
     * line the release workflow adds. Notes are a short "- " list: each item becomes a "• " line. Light
     * markdown removed; capped so the window stays on screen.
     */
    fun notesOf(body: String?): String {
        val text = body.orEmpty().replace("\r", "").lineSequence()
            .takeWhile { !it.startsWith("Install or update") && !it.startsWith("SHA-256") }
            .map { it.trim() }
            .map { if (it.startsWith("- ") || it.startsWith("* ")) "• " + it.drop(2).trim() else it }
            .map { it.replace("**", "").replace("`", "") }
            .joinToString("\n").trim().replace(Regex("\n{3,}"), "\n\n")
        return if (text.length <= 600) text else text.take(600).substringBeforeLast(' ') + "…"
    }

    fun latest(): Update? = if (BuildConfig.OFFICIAL) latestRelease() else latestCommit()

    /** "v3.1.0" → 30100, the same rule as the build (major·10000 + minor·100 + patch). */
    fun codeOf(tag: String): Int? {
        val v = tag.removePrefix("v").split('.').map { it.toIntOrNull() ?: return null }
        return if (v.size == 3) v[0] * 10_000 + v[1] * 100 + v[2] else null
    }

    /**
     * The highest-versioned published release (pre-releases count too: Veil's first releases were marked that
     * way); drafts are never listed.
     */
    private fun latestRelease(): Update? {
        val (code, text) = runCatching {
            Http.call("GET", "https://api.github.com/repos/$REPO/releases?per_page=20", mapOf("Accept" to "application/vnd.github+json"))
        }.getOrNull() ?: return null
        if (code != 200) return null
        val all = runCatching { JSONArray(text) }.getOrNull() ?: return null
        val releases = (0 until all.length()).map { all.getJSONObject(it) }
            .filter { !it.optBoolean("draft") && codeOf(it.optString("tag_name")) != null }
            .sortedByDescending { codeOf(it.optString("tag_name"))!! }
        val r = releases.firstOrNull() ?: return null
        val tag = r.str("tag_name") ?: return null
        val versionCode = codeOf(tag) ?: return null
        val assets = r.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        val time = runCatching { Instant.parse(r.str("published_at")).toEpochMilli() }.getOrDefault(0L)
        val title = r.str("name") ?: tag
        return Update(
            tag, time, title, versionCode,
            apk.str("browser_download_url"),
            apk.str("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
            allNotes(releases.filter { codeOf(it.optString("tag_name"))!! > BuildConfig.VERSION_CODE }.ifEmpty { listOf(r) }),
        )
    }

    /** A line holding only this marks a version's heading in [allNotes] (the update window shows it in bold). */
    const val HEADING = "## "

    /**
     * What's new in every version since this one, newest first, each under its version number (just the notes
     * when there's one). The oldest are left out past [MAX_ALL] characters, so the window stays on screen.
     */
    fun allNotes(newer: List<JSONObject>): String {
        val parts = newer.map { it.optString("tag_name").removePrefix("v") to notesOf(it.str("body")) }.filter { it.second.isNotBlank() }
        if (parts.size <= 1) return parts.firstOrNull()?.second.orEmpty()
        val sb = StringBuilder()
        var shown = 0
        for ((v, n) in parts) {
            val block = "$HEADING$v\n$n"
            if (shown > 0 && sb.length + block.length > MAX_ALL) break
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(block); shown++
        }
        if (shown < parts.size) sb.append("\n\nAnd ${parts.size - shown} earlier update${if (parts.size - shown > 1) "s" else ""}: see trbrnt.github.io/Veil")
        return sb.toString()
    }
    private const val MAX_ALL = 1_100

    private fun latestCommit(): Update? {
        val (code, text) = runCatching {
            Http.call(
                "GET", "https://api.github.com/repos/$REPO/commits?path=source&per_page=1",
                mapOf("Accept" to "application/vnd.github+json"),
            )
        }.getOrNull() ?: return null
        if (code != 200) return null
        val c = runCatching { JSONArray(text).getJSONObject(0) }.getOrNull() ?: return null
        val commit = c.obj("commit") ?: return null
        val date = commit.obj("committer")?.str("date") ?: commit.obj("author")?.str("date") ?: return null
        val time = runCatching { Instant.parse(date).toEpochMilli() }.getOrNull() ?: return null
        val title = commit.str("message")?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        return Update(c.str("sha") ?: return null, time, title)
    }
}
