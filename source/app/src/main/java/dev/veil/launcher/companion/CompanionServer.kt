package dev.veil.launcher.companion

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import dev.veil.launcher.BuildConfig
import dev.veil.launcher.data.MyPhotos
import dev.veil.launcher.setup.MiniHttp
import org.json.JSONObject
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking

/**
 * The phone companion: a page the TV serves on the home network whenever Veil runs, for phones paired once
 * by scanning a QR code on the TV (Veil menu → Phone companion). Every API call needs the phone's token
 * ([Phones]); only home-network addresses get an answer at all. No cloud, nothing leaves the house.
 *
 * Pairing codes exist only while the TV shows the pairing screen and work once. The port stays the same
 * across restarts (8730 when free), so a phone's saved page keeps working until the TV's address changes.
 * The installer app finds the TV again with NSD (`_veil._tcp`).
 */
object CompanionServer {
    const val TAG = "VeilCompanion"
    private val PORTS = 8730..8736
    private const val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"

    private lateinit var app: Context
    private val random = SecureRandom()
    private val main = Handler(Looper.getMainLooper())
    /** Up to 16 requests at once; past that a new connection is closed straight away (nothing queues up). */
    private val pool = java.util.concurrent.ThreadPoolExecutor(2, 16, 30, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue()) { r -> Thread(r, "veil-companion").apply { isDaemon = true } }
    /** Open connections per address: one device can't take every worker. */
    private val perAddress = java.util.concurrent.ConcurrentHashMap<java.net.InetAddress, java.util.concurrent.atomic.AtomicInteger>()
    private const val PER_ADDRESS = 10 // a browser opens up to 6 at once (thumbnails), plus a poll or two
    @Volatile private var started = false
    @Volatile var port = 0
        private set

    /** The pairing code the TV is showing right now (null when the pairing screen is closed). Compose state. */
    var pairCode by mutableStateOf<String?>(null)
        private set
    @Volatile private var code: String? = null
    /** The same pairing as a 6-digit code to type in (the Veil phone app, a laptop without a camera). */
    var pairPin by mutableStateOf<String?>(null)
        private set
    @Volatile private var pin: String? = null
    private val media by lazy { RemoteMedia(app) }
    /** Guest invites made on a paired phone: code → (hours the guest gets, until when the code works). */
    private val guestCodes = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()
    /** TMDB sign-in started from the companion's settings: the one-time code its return address carries. */
    @Volatile private var tmdbNonce: String? = null
    /** What a guest may use: what's playing, the remote, search, sharing, the TV's apps. Not settings or history. */
    private val GUEST_PATHS = setOf("/api/hello", "/api/np", "/api/np/art", "/api/np/lyrics", "/api/type", "/api/search",
        "/api/open", "/api/share", "/api/apps", "/api/apps/icon", "/api/ambient", "/api/forget")

    fun pauseMedia() { media.act(JSONObject().put("do", "pause")) }
    /** Veil's home screen state (Continue Watching, the chosen player), set while MainActivity exists. */
    @Volatile var state: dev.veil.launcher.LauncherState? = null

    fun start(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        Phones.init(app)
        dev.veil.launcher.ui.ThemeState.load(app) // the page's colours before Veil's home screen has opened
        thread(name = "veil-companion-accept", isDaemon = true) { serve() }
    }

    /** Binds (the last port first, so saved pages keep working), answers, and binds again if the socket dies. */
    private fun serve() {
        val prefs = app.getSharedPreferences("companion", Context.MODE_PRIVATE)
        var registered = false
        while (true) {
            val last = prefs.getInt("port", 0)
            val s = (listOf(last) + PORTS).filter { it > 0 }.distinct()
                .firstNotNullOfOrNull { p -> runCatching { ServerSocket(p) }.getOrNull() }
            if (s == null) { Thread.sleep(10_000); continue }
            port = s.localPort
            if (port != last) prefs.edit().putInt("port", port).apply()
            Log.i(TAG, "companion on port $port")
            if (!registered) { registered = true; advertise(port) }
            runCatching {
                s.use {
                    while (true) {
                        val c = s.accept()
                        if (!MiniHttp.isLan(c.inetAddress)) { runCatching { c.close() }; continue }
                        val addr = c.inetAddress
                        val n = perAddress.computeIfAbsent(addr) { java.util.concurrent.atomic.AtomicInteger() }
                        if (n.incrementAndGet() > PER_ADDRESS) { n.decrementAndGet(); runCatching { c.close() }; continue }
                        val job = Runnable {
                            try { runCatching { c.use { handle(it) } }.onFailure { Log.w(TAG, "request failed", it) } }
                            finally { if (n.decrementAndGet() <= 0) perAddress.remove(addr, n) }
                        }
                        try { pool.execute(job) } catch (_: java.util.concurrent.RejectedExecutionException) {
                            n.decrementAndGet(); runCatching { c.close() }
                        }
                    }
                }
            }.onFailure { Log.w(TAG, "server stopped, restarting", it) }
            Thread.sleep(5_000)
        }
    }

    /** Lets the installer app find the TV on the network when its address has changed. */
    private fun advertise(port: Int) = runCatching {
        val info = NsdServiceInfo().apply { serviceName = "Veil"; serviceType = "_veil._tcp"; setPort(port); setAttribute("id", tvId) }
        app.getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i(TAG, "advertised as ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, error: Int) { Log.w(TAG, "NSD registration failed: $error") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, error: Int) {}
        })
    }.onFailure { Log.w(TAG, "NSD unavailable", it) }

    // ---- Pairing (only while the TV's pairing screen is open) ----

    /** Called when the pairing screen opens; shows a fresh code. */
    @Synchronized fun openPairing() { wrong = 0; main.post { pairLocked = false }; newCode() }

    @Synchronized fun closePairing() {
        code = null; pin = null
        main.post { pairCode = null; pairPin = null }
    }

    /** True after too many wrong codes: pairing stays shut until the pairing screen is opened again. Compose state. */
    var pairLocked by mutableStateOf(false)
        private set
    /** Wrong codes since the pairing screen opened (not reset by new codes, so guessing has a hard limit). */
    private var wrong = 0
    private const val MAX_WRONG = 10

    /** This TV, for the phone app (two TVs with Veil in one home): random, made once, says nothing about the TV. */
    val tvId: String by lazy {
        val p = app.getSharedPreferences("companion", Context.MODE_PRIVATE)
        p.getString("tv_id", null) ?: (1..12).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("").also { p.edit().putString("tv_id", it).apply() }
    }

    /** The address the QR code holds (the code sits after #, so it never reaches a log or a Referer). */
    fun pairUrl(code: String): String? =
        MiniHttp.lanAddress(app)?.takeIf { port > 0 }?.let { "http://$it:$port/#pair=$code" }

    private fun newCode() {
        val c = (1..10).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        val p = String.format(java.util.Locale.ROOT, "%06d", random.nextInt(1_000_000))
        code = c; pin = p
        main.post { pairCode = c; pairPin = p }
    }

    @Synchronized private fun pair(given: String, name: String): JSONObject {
        // A guest invite from a paired phone (works once, for 15 minutes).
        guestCodes.remove(given.trim())?.let { (hours, until) ->
            if (System.currentTimeMillis() > until) return JSONObject().put("error", "expired")
            val (phone, token) = Phones.add(name.ifBlank { "Guest" }, guestHours = hours)
            Log.i(TAG, "paired a guest")
            return info(phone).put("token", token)
        }
        val c = code ?: return JSONObject().put("error", if (pairLocked) "locked" else "closed")
        val g = given.trim().lowercase().filter { !it.isWhitespace() }.toByteArray()
        if (!MessageDigest.isEqual(c.toByteArray(), g) && !MessageDigest.isEqual(pin.orEmpty().toByteArray(), g)) {
            // Guessing gets nowhere: a second's pause per wrong code (this method is synchronized, so for everyone),
            // new codes after every 5, and after 10 pairing shuts until the screen is opened again on the TV.
            Thread.sleep(1_000)
            if (++wrong >= MAX_WRONG) {
                closePairing(); main.post { pairLocked = true }
                Log.w(TAG, "pairing shut after $MAX_WRONG wrong codes")
                return JSONObject().put("error", "locked")
            }
            if (wrong % 5 == 0) newCode()
            return JSONObject().put("error", "code")
        }
        val (phone, token) = Phones.add(name)
        newCode() // each code pairs one phone
        Log.i(TAG, "paired a phone")
        return info(phone).put("token", token)
    }

    /** Your photos in Ambient: the list, removing one, and "only mine". */
    private fun photos(method: String, b: JSONObject): JSONObject {
        if (method == "POST") when (b.optString("do")) {
            "delete" -> {
                val ids = b.optJSONArray("ids")
                if (ids != null) (0 until minOf(ids.length(), MyPhotos.MAX)).forEach { MyPhotos.delete(app, ids.optString(it)) }
                else MyPhotos.delete(app, b.optString("id"))
            }
            "only" -> MyPhotos.setOnlyMine(app, b.optBoolean("on"))
            else -> return JSONObject().put("error", "unknown")
        }
        val ids = org.json.JSONArray(); MyPhotos.ids(app).forEach { ids.put(it) }
        return JSONObject().put("items", ids).put("onlyMine", MyPhotos.onlyMine(app)).put("max", MyPhotos.MAX)
    }

    /** Typing into the TV's focused text field, Back and Home, through Veil's accessibility helper. */
    private fun type(method: String, b: JSONObject): JSONObject {
        val svc = dev.veil.launcher.HomeButtonService.instance
            ?: return JSONObject().put("error", "Veil's Home button helper is off on the TV, so it can't type")
        if (method != "POST") return svc.fieldState()
        val ok = when (b.optString("do")) {
            "text" -> svc.setText(b.optString("text").take(500))
            "enter" -> svc.enter()
            "back" -> svc.back()
            "dpad" -> if (android.os.Build.VERSION.SDK_INT < 33) return JSONObject().put("error", "nodpad") else svc.dpad(b.optString("key"))
            "home" -> { svc.goHome(); true }
            else -> return JSONObject().put("error", "unknown")
        }
        return if (ok) JSONObject().put("ok", true) else JSONObject().put("error", "nofield")
    }

    // ---- HTTP ----

    private fun tvName(): String =
        runCatching { Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL

    private fun info(phone: Phones.Phone): JSONObject {
        val theme = dev.veil.launcher.ui.ThemeState.current
        fun hex(c: androidx.compose.ui.graphics.Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)
        return JSONObject().put("tv", tvName()).put("phone", phone.name).put("version", BuildConfig.VERSION_NAME)
            .put("guest", phone.guest).put("expires", phone.expires).put("id", tvId)
            .put("dpad", android.os.Build.VERSION.SDK_INT >= 33)
            .put("look", JSONObject().put("bg", hex(theme.bg)).put("accent", hex(theme.accent)))
    }

    private fun handle(c: Socket) {
        c.soTimeout = 10_000
        // Small bodies only, except a photo upload from a paired phone (checked before the body is read).
        val r = MiniHttp.read(c.getInputStream()) { path, headers ->
            when {
                path == "/api/photos/upload" && Phones.check(bearer(headers))?.takeIf { !it.guest } != null -> 30_000_000
                path == "/api/restore" && Phones.check(bearer(headers))?.takeIf { !it.guest } != null -> 512_000
                else -> 8_192
            }
        } ?: return
        val out = c.getOutputStream()
        if (r.tooBig) return MiniHttp.json(out, JSONObject().put("error", "toobig"), "413 Payload Too Large")
        when {
            r.method == "GET" && (r.path == "/" || r.path == "/index.html") -> {
                val html = app.assets.open("companion/index.html").use { it.readBytes() }
                MiniHttp.send(out, "200 OK", "text/html; charset=utf-8", html)
            }
            // Settings: Veil's phone setup page, run with the phone's key (it asks /setup/api/…).
            r.method == "GET" && (r.path == "/setup" || r.path == "/setup/") -> {
                val html = app.assets.open("setup/index.html").use { it.readBytes() }
                MiniHttp.send(out, "200 OK", "text/html; charset=utf-8", html)
            }
            r.path == "/tmdb-done" -> {
                val n = tmdbNonce
                if (n == null || r.query["n"] != n) return MiniHttp.text(out, "403 Forbidden", "Wrong key")
                tmdbNonce = null
                val token = r.query["request_token"]
                val ok = r.query["approved"] == "true" && token != null && runCatching { dev.veil.launcher.data.TmdbAccount.finish(token) }.getOrDefault(false)
                MiniHttp.send(out, "200 OK", "text/html; charset=utf-8", dev.veil.launcher.setup.SetupServer.donePage(ok).toByteArray())
            }
            r.path.startsWith("/setup/api/") -> {
                Phones.check(bearer(r.headers))?.takeIf { !it.guest }
                    ?: return MiniHttp.json(out, JSONObject().put("error", "unpaired"), "401 Unauthorized")
                val s = state ?: return MiniHttp.json(out, JSONObject().put("error", "Veil isn't running on the TV. Press Home on the remote once"))
                val res = runCatching {
                    when (r.path) {
                        "/setup/api/state" -> runBlocking(kotlinx.coroutines.Dispatchers.Main) { s.setupState() }
                        "/setup/api/do" -> {
                            val b = body(r)
                            if (b.optString("do") == "done") JSONObject().put("ok", true) // the TV's own setup screen isn't involved
                            else {
                                val n = (1..16).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
                                if (b.optString("do") == "tmdb.start") tmdbNonce = n
                                dev.veil.launcher.setup.SetupServer.act(b, s, "http://${MiniHttp.lanAddress(app)}:$port/tmdb-done?n=$n")
                            }
                        }
                        else -> JSONObject().put("error", "unknown")
                    }
                }.getOrElse { Log.w(TAG, "settings failed", it); JSONObject().put("error", it.message ?: "failed") }
                MiniHttp.json(out, res)
            }
            // Which TV this is (a random ID, nothing about the TV), so the phone app can tell two Veil TVs apart.
            r.path == "/api/id" -> MiniHttp.json(out, JSONObject().put("id", tvId))
            r.path == "/api/pair" && r.method == "POST" -> {
                val b = body(r)
                MiniHttp.json(out, pair(b.optString("code"), b.optString("name")))
            }
            r.path.startsWith("/api/") -> {
                val phone = Phones.check(bearer(r.headers))
                    ?: return MiniHttp.json(out, JSONObject().put("error", "unpaired"), "401 Unauthorized")
                if (phone.guest && r.path !in GUEST_PATHS) return MiniHttp.json(out, JSONObject().put("error", "Guests can't use this"), "403 Forbidden")
                api(out, r, phone)
            }
            else -> MiniHttp.text(out, "404 Not Found", "Not found")
        }
    }

    private fun bearer(headers: Map<String, String>) = headers["authorization"]?.removePrefix("Bearer ")?.trim()

    private fun body(r: MiniHttp.Request) = runCatching { JSONObject(r.body.ifBlank { "{}" }) }.getOrDefault(JSONObject())

    /** Calls from a paired phone. Later steps add Now playing, Continue Watching, search, typing and photos. */
    private fun api(out: OutputStream, r: MiniHttp.Request, phone: Phones.Phone) {
        if (r.path == "/api/photos/thumb") {
            val f = MyPhotos.file(app, r.query["id"].orEmpty(), thumb = true) ?: return MiniHttp.text(out, "404 Not Found", "No such photo")
            return MiniHttp.send(out, "200 OK", "image/jpeg", f.readBytes())
        }
        if (r.path == "/api/apps/icon") {
            val s = state ?: return MiniHttp.text(out, "404 Not Found", "Veil isn't running")
            val png = runCatching { More.appIcon(s, r.query["pkg"].orEmpty()) }.getOrNull() ?: return MiniHttp.text(out, "404 Not Found", "No icon")
            return MiniHttp.send(out, "200 OK", "image/png", png)
        }
        if (r.path == "/api/backup") {
            val bytes = More.backup(app).toString(2).toByteArray()
            return MiniHttp.send(out, "200 OK", "application/json; charset=utf-8", bytes,
                "Content-Disposition: attachment; filename=\"veil-settings.json\"\r\n")
        }
        if (r.path == "/api/np/art") {
            val jpeg = runCatching { media.art() }.getOrNull() ?: return MiniHttp.text(out, "404 Not Found", "No artwork")
            return MiniHttp.send(out, "200 OK", "image/jpeg", jpeg)
        }
        val res = runCatching {
            when (r.path) {
                "/api/hello" -> info(phone)
                "/api/np" -> if (r.method == "POST") media.act(body(r)) else media.state()
                "/api/type" -> type(r.method, body(r))
                "/api/np/lyrics" -> media.lyrics()
                "/api/sleep" -> More.sleep(media, state, if (r.method == "POST") body(r) else null)
                "/api/phones" -> More.phones(phone, if (r.method == "POST") body(r) else null)
                "/api/restore" -> if (r.method == "POST") More.restore(app, r.body) else JSONObject().put("error", "unknown")
                "/api/guest" -> {
                    val hours = body(r).optInt("hours", 24).coerceIn(1, 24 * 7)
                    val gc = (1..12).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
                    guestCodes.entries.removeIf { it.value.second < System.currentTimeMillis() }
                    guestCodes[gc] = hours to System.currentTimeMillis() + 15 * 60_000L
                    val url = "http://${MiniHttp.lanAddress(app)}:$port/#guest=$gc"
                    JSONObject().put("url", url).put("svg", More.qrSvg(url)).put("hours", hours)
                }
                "/api/apps", "/api/ambient", "/api/dns", "/api/viz", "/api/status" -> {
                    val s = state ?: return MiniHttp.json(out, JSONObject().put("error", "Veil isn't running on the TV. Press Home on the remote once"))
                    val b = if (r.method == "POST") body(r) else null
                    when (r.path) {
                        "/api/apps" -> if (b != null) More.launch(s, b.optString("pkg")) else More.apps(s)
                        "/api/ambient" -> More.ambient(s)
                        "/api/dns" -> More.dns(s, b, b != null, withStats = r.query["stats"] == "1")
                        "/api/viz" -> More.viz(app, s, b)
                        else -> More.status(app, s, b)
                    }
                }
                "/api/photos" -> photos(r.method, body(r))
                "/api/photos/upload" -> when {
                    r.method != "POST" || r.raw.isEmpty() -> JSONObject().put("error", "No picture")
                    MyPhotos.ids(app).size >= MyPhotos.MAX -> JSONObject().put("error", "The TV holds up to ${MyPhotos.MAX} photos. Remove some first")
                    else -> MyPhotos.add(app, r.raw)?.let { JSONObject().put("id", it) }
                        ?: JSONObject().put("error", "The TV couldn't read that picture")
                }
                "/api/cw", "/api/search", "/api/open", "/api/share" -> {
                    val s = state ?: return MiniHttp.json(out, JSONObject().put("error", "Veil isn't running on the TV. Press Home on the remote once"))
                    if (r.path == "/api/share") Share.handle(body(r).optString("text"), s)
                    else Watching.handle(r.path, r.method, body(r), s)
                }
                "/api/forget" -> { Phones.forget(phone.id); JSONObject().put("ok", true) }
                else -> JSONObject().put("error", "unknown")
            }
        }.getOrElse { Log.w(TAG, "api failed", it); JSONObject().put("error", "failed") }
        MiniHttp.json(out, res)
    }
}
