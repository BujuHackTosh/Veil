package dev.veil.installer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Veil's newest release on GitHub, and the install report. */
object Net {
    const val REPO = "trbrnt/Veil"
    private const val REPORTS = "https://veil-reports.veil-launcher.workers.dev"
    private const val TV_LIST = "https://raw.githubusercontent.com/$REPO/data/tvs.json"

    class Release(val tag: String, val url: String, val name: String, val sha256: String?, val size: Long, val notes: String = "")

    /** "v3.1.2" or "3.1.2" as major*10000+minor*100+patch (Veil's versionCode), or null. */
    fun versionCode(tag: String) = code(tag.trim())

    private fun open(url: String, method: String = "GET", accept: String = "application/vnd.github+json"): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("User-Agent", "Veil-installer")
            setRequestProperty("Accept", accept)
        }

    private fun getText(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("GitHub answered ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
    }

    private val VERSION = Regex("""^v?(\d+)\.(\d+)\.(\d+)$""")
    private fun code(tag: String) = VERSION.find(tag)?.destructured?.let { (a, b, c) -> a.toInt() * 10_000 + b.toInt() * 100 + c.toInt() }

    /** The highest-versioned published release, betas included (drafts are never listed). Not the installer's own releases. */
    fun latestVeil(): Release {
        val list = JSONArray(getText("https://api.github.com/repos/$REPO/releases?per_page=20"))
        val rel = (0 until list.length()).map { list.getJSONObject(it) }
            .filter { !it.optBoolean("draft") && code(it.optString("tag_name")) != null }
            .maxByOrNull { code(it.optString("tag_name"))!! } ?: throw java.io.IOException("There's no Veil release on GitHub yet.")
        val assets = rel.optJSONArray("assets") ?: JSONArray()
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { val n = it.optString("name"); n.endsWith(".apk") && n.startsWith("veil-") && !n.startsWith("veil-installer") }
            ?: throw java.io.IOException("The release has no APK file.")
        return Release(
            rel.getString("tag_name"), apk.getString("browser_download_url"), apk.getString("name"),
            apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"), apk.optLong("size"),
            // What's new: the text before the "Install or update" part the release workflow adds.
            rel.optString("body").substringBefore("Install or update").trim().take(600),
        )
    }

    /** This phone app's own release (the fixed tag "installer"), for its update check. */
    class AppRelease(val version: String, val code: Int, val notes: String, val apk: Release)

    fun latestApp(): AppRelease {
        val rel = JSONObject(getText("https://api.github.com/repos/$REPO/releases/tags/installer"))
        val name = rel.optString("name")
        val (a, b, c) = Regex("""(\d+)\.(\d+)\.(\d+)""").find(name)?.destructured ?: throw java.io.IOException("No version in \"$name\"")
        val assets = rel.optJSONArray("assets") ?: JSONArray()
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name") == "veil-installer.apk" }
            ?: throw java.io.IOException("The release has no APK file.")
        val body = rel.optString("body")
        val sha = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
            ?: Regex("""SHA-256 of veil-installer\.apk: `([0-9a-f]{64})`""").find(body)?.groupValues?.get(1)
        return AppRelease(
            "$a.$b.$c", a.toInt() * 10_000 + b.toInt() * 100 + c.toInt(),
            // The notes are the part before the fixed text the release workflow adds.
            body.substringBefore("\n\nThe Android phone app").trim().take(600),
            Release("installer", apk.getString("browser_download_url"), "veil-installer.apk", sha, apk.optLong("size")),
        )
    }

    /** Downloads to [file] with [progress] 0..1; checks the SHA-256 when GitHub lists one. */
    fun download(rel: Release, file: File, progress: (Float) -> Unit) {
        // GitHub redirects release downloads to its storage; follow it (HttpURLConnection won't across hosts).
        var c = open(rel.url, accept = "application/octet-stream").apply { instanceFollowRedirects = false }
        var hops = 0
        while (c.responseCode in 300..399 && hops++ < 5) {
            val next = c.getHeaderField("Location") ?: break
            c.disconnect()
            c = open(next, accept = "application/octet-stream").apply { instanceFollowRedirects = false }
        }
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("Download failed (${c.responseCode})")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: rel.size
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (total > 0) progress(done.toFloat() / total)
                    }
                }
            }
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (rel.sha256 != null && !got.equals(rel.sha256, ignoreCase = true)) {
                file.delete(); throw java.io.IOException("The download was damaged (checksum mismatch). Try again.")
            }
        } finally { c.disconnect() }
    }

    /** "Works on your TV": the number of TVs like this one that installed and started Veil (3 or more), or null. */
    fun knownTv(key: String): Pair<String, Int>? = runCatching {
        val list = JSONObject(getText(TV_LIST)).getJSONArray("tvs")
        (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.optString("key") == key }
            ?.let { it.getString("name") to it.getInt("tvs") }
    }.getOrNull()

    /** Sends the anonymous install report (only called after the person said yes). */
    fun sendReport(report: JSONObject): Boolean = runCatching {
        val c = open("$REPORTS/v1/report", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(report.toString().toByteArray()) }
        val ok = c.responseCode in 200..299
        c.disconnect(); ok
    }.getOrDefault(false)
}

/** TV names and report values: the same rules as prettyName in reports/worker.js and Pretty-Name in install.ps1. */
object Names {
    private val CODENAMES = mapOf(
        "kirkwood" to "Google TV Streamer 4K", "sabrina" to "Chromecast with Google TV (4K)", "boreal" to "Chromecast with Google TV (HD)",
        "mdarcy" to "NVIDIA SHIELD TV Pro", "sif" to "NVIDIA SHIELD TV", "darcy" to "NVIDIA SHIELD TV", "foster" to "NVIDIA SHIELD TV",
    )
    private val BRANDS = mapOf(
        "tcl" to "TCL", "lg" to "LG", "lge" to "LG", "nvidia" to "NVIDIA", "tpv" to "Philips", "philips" to "Philips", "hisense" to "Hisense",
        "onn" to "onn.", "walmart" to "onn.", "xiaomi" to "Xiaomi", "sony" to "Sony", "sharp" to "Sharp", "google" to "Google", "jvc" to "JVC",
        "rca" to "RCA", "jbl" to "JBL", "mecool" to "MECOOL", "iffalcon" to "iFFALCON", "skyworth" to "Skyworth", "toshiba" to "Toshiba",
        "panasonic" to "Panasonic", "thomson" to "Thomson", "nokia" to "Nokia", "motorola" to "Motorola", "homatics" to "Homatics",
        "ugoos" to "Ugoos", "formuler" to "Formuler", "dune" to "Dune HD", "vu" to "Vu", "realme" to "realme", "bouygues" to "Bouygues",
    )
    private val GENERIC = setOf("android", "alps", "generic", "unknown", "rockchip", "amlogic", "mediatek", "mtk", "realtek", "allwinner", "atv", "full")

    fun pretty(brand: String, manufacturer: String, model: String, device: String): String {
        CODENAMES[device.lowercase()]?.let { return it }
        var b = listOf(brand, manufacturer).firstOrNull { it.isNotEmpty() && it.lowercase() !in GENERIC } ?: return model
        b = BRANDS[b.lowercase()] ?: if (Regex("^[a-z]+$|^[A-Z]{4,}$").matches(b)) b[0].uppercase() + b.substring(1).lowercase() else b
        return if (model.lowercase().startsWith(b.lowercase().trimEnd('.'))) model else "$b $model"
    }

    /** Only letters, digits and a few signs, at most 48 characters: the report server refuses anything else. */
    fun clean(text: String): String {
        var t = text.replace(Regex("[^A-Za-z0-9 ._()+/-]"), "").trim()
        if (t.length > 48) t = t.substring(0, 48).trim()
        return t.ifEmpty { "unknown" }
    }
}
