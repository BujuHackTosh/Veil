package dev.veil.launcher.setup

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import dev.veil.launcher.LauncherState
import dev.veil.launcher.data.Config
import dev.veil.launcher.data.TmdbAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * The phone setup page, served by the TV itself on the home network: no server in between, nothing leaves
 * the house except the sign-ins the person chooses. It only runs while the TV shows the setup screen, and
 * every API call must carry the random key from the QR code / link, so other devices on the network can't
 * read or change anything.
 */
class SetupServer(private val context: Context, private val state: LauncherState) {
    private var socket: ServerSocket? = null
    @Volatile private var running = false
    val key: String = (1..10).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
    var port = 0
        private set

    /** The address to open on the phone, or null if the TV has no IPv4 address on the network. */
    val url: String?
        get() = lanAddress()?.let { "http://$it:$port/?k=$key" }

    fun start() {
        if (running) return
        val s = (PORTS).firstNotNullOfOrNull { p -> runCatching { ServerSocket(p) }.getOrNull() } ?: ServerSocket(0)
        socket = s; port = s.localPort; running = true
        thread(name = "veil-setup", isDaemon = true) {
            while (running) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { c.use { handle(it) } }.onFailure { Log.w(TAG, "request failed", it) } }
            }
        }
        current = this
        Log.i(TAG, "phone setup on port $port")
    }

    fun stop() {
        if (current === this) current = null
        running = false
        runCatching { socket?.close() }
        socket = null
    }

    // ---- HTTP (just enough of it: one request per connection) ----

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String)

    private fun read(input: InputStream): Request? {
        val inp = BufferedInputStream(input)
        fun line(): String? {
            val b = ByteArrayOutputStream()
            while (true) {
                val c = inp.read()
                if (c == -1) return if (b.size() == 0) null else b.toString("UTF-8")
                if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
                b.write(c)
                if (b.size() > 8192) return null
            }
        }
        val first = line() ?: return null
        val parts = first.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val l = line() ?: break
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65_536) ?: 0
        val body = ByteArray(len)
        var got = 0
        while (got < len) { val n = inp.read(body, got, len - got); if (n < 0) break; got += n }
        val target = parts[1]
        val q = target.substringAfter('?', "")
        val query = q.split('&').filter { '=' in it }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        return Request(parts[0], target.substringBefore('?'), query, headers, String(body, 0, got, Charsets.UTF_8))
    }

    private fun send(out: OutputStream, status: String, type: String, body: ByteArray, extra: String = "") {
        val head = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\nReferrer-Policy: no-referrer\r\n$extra\r\n"
        out.write(head.toByteArray()); out.write(body); out.flush()
    }

    private fun json(out: OutputStream, j: JSONObject, status: String = "200 OK") =
        send(out, status, "application/json; charset=utf-8", j.toString().toByteArray())

    private fun handle(c: Socket) {
        c.soTimeout = 20_000
        val r = read(c.getInputStream()) ?: return
        val out = c.getOutputStream()
        when {
            r.method == "GET" && (r.path == "/" || r.path == "/index.html") -> {
                val html = context.assets.open("setup/index.html").use { it.readBytes() }
                send(out, "200 OK", "text/html; charset=utf-8", html)
            }
            // TMDB sends the person back here after they approve (or deny) Veil.
            r.path == "/tmdb-done" -> {
                if (r.query["k"] != key) return send(out, "403 Forbidden", "text/plain", "Wrong key".toByteArray())
                val token = r.query["request_token"]
                val ok = r.query["approved"] == "true" && token != null && runCatching { TmdbAccount.finish(token) }.getOrDefault(false)
                send(out, "200 OK", "text/html; charset=utf-8", donePage(ok).toByteArray())
            }
            r.path.startsWith("/api/") -> {
                val k = r.headers["x-veil-key"] ?: r.query["k"]
                if (k != key) return json(out, JSONObject().put("error", "key"), "403 Forbidden")
                val body = runCatching { JSONObject(r.body.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                val res = runCatching {
                    when (r.path) {
                        "/api/state" -> onMain { state.setupState() }
                        "/api/do" -> act(body)
                        else -> JSONObject().put("error", "unknown")
                    }
                }.getOrElse { Log.w(TAG, "api failed", it); JSONObject().put("error", it.message ?: "failed") }
                json(out, res)
            }
            else -> send(out, "404 Not Found", "text/plain", "Not found".toByteArray())
        }
    }

    /** Shown in the TMDB tab after approving; the setup tab notices the sign-in by itself. */
    private fun donePage(ok: Boolean): String {
        val (title, text) = if (ok) "TMDB is connected" to "Go back to the Veil setup tab to continue. You can close this tab."
        else "TMDB wasn't connected" to "Veil wasn't approved. Go back to the Veil setup tab to try again or skip it."
        return """<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title</title><style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:#15171C;color:#F4F5F7;
font:16px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;text-align:center;padding:24px}
h1{font-size:26px;letter-spacing:-.02em;margin:16px 0 8px}p{color:rgba(244,245,247,.65);max-width:340px;margin:0 auto}
.m{font-size:44px;color:${if (ok) "#7BE495" else "#FF8A80"}}</style></head><body><div><div class="m">${if (ok) "✓" else "✕"}</div>
<h1>$title</h1><p>$text</p></div><script>setTimeout(()=>{try{window.close()}catch(e){}},1500)</script></body></html>"""
    }

    /** Runs on the main thread (Compose state lives there) and waits for the result. */
    private fun <T> onMain(block: () -> T): T = runBlocking(Dispatchers.Main) { block() }

    /** One endpoint for every change: {"do": "...", ...}. Network checks run here, off the main thread. */
    private fun act(b: JSONObject): JSONObject {
        val ok = JSONObject().put("ok", true)
        return when (b.optString("do")) {
            "tmdb.start" -> {
                val token = TmdbAccount.requestToken()
                val back = "http://${lanAddress()}:$port/tmdb-done?k=$key"
                JSONObject().put("url", TmdbAccount.approveUrl(token, back))
            }
            "tmdb.disconnect" -> { TmdbAccount.disconnect(); ok }
            "tmdb.key" -> {
                val k = b.optString("key").trim()
                if (k.isEmpty()) { Config.setTmdbKey(null); ok }
                else if (Checks.tmdbKey(k)) { Config.setTmdbKey(k); ok }
                else JSONObject().put("error", "TMDB didn't accept that key")
            }
            "nextdns.profiles" -> {
                val list = Checks.nextDnsProfiles(b.optString("key").trim())
                    ?: return JSONObject().put("error", "NextDNS didn't accept that API key")
                val arr = org.json.JSONArray()
                list.forEach { (id, name) -> arr.put(JSONObject().put("id", id).put("name", name)) }
                JSONObject().put("profiles", arr)
            }
            "nextdns" -> {
                val profile = b.optString("profile").trim(); val apiKey = b.optString("key").trim()
                when (Checks.nextDns(profile, apiKey)) {
                    Checks.NextDns.OK -> { onMain { state.useNextDns(profile, apiKey) }; ok }
                    Checks.NextDns.BAD_KEY -> JSONObject().put("error", "NextDNS didn't accept that API key")
                    Checks.NextDns.BAD_PROFILE -> JSONObject().put("error", "No profile with that ID on this NextDNS account")
                    Checks.NextDns.OFFLINE -> JSONObject().put("error", "Couldn't reach NextDNS. Try again")
                }
            }
            "weather.search" -> {
                val arr = org.json.JSONArray()
                dev.veil.launcher.data.Weather.search(b.optString("q")).forEach {
                    arr.put(JSONObject().put("name", it.name).put("region", it.region).put("lat", it.lat).put("lon", it.lon).put("country", it.country))
                }
                JSONObject().put("places", arr)
            }
            else -> onMain { state.setupAction(b) }
        }
    }

    /** The TV's IPv4 address on the current network. */
    private fun lanAddress(): String? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
            ?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }.getOrNull()

    companion object {
        const val TAG = "VeilSetup"
        val PORTS = 8737..8747
        const val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        /** The server that's running (the setup screen is open), for the install script's SETUP_URL. */
        @Volatile var current: SetupServer? = null
    }
}
