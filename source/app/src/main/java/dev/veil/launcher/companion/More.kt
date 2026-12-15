package dev.veil.launcher.companion

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.graphics.asAndroidBitmap
import dev.veil.launcher.BuildConfig
import dev.veil.launcher.LauncherState
import dev.veil.launcher.data.NextDnsStats
import dev.veil.launcher.viz.VizSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * The companion's "More" features: TV apps, ad blocking, the sleep timer, the visualizer, Veil's status and
 * updates, settings backup, paired phones and guests, and starting Ambient. Each goes through Veil's own
 * state, so the TV and the phone always agree.
 */
internal object More {
    private fun <T> onMain(block: () -> T): T = runBlocking(Dispatchers.Main) { block() }
    private val main = Handler(Looper.getMainLooper())

    // ---- TV apps: a grid on the phone, tap to open on the TV ----

    private val iconCache = ConcurrentHashMap<String, ByteArray>()

    fun apps(state: LauncherState): JSONObject = onMain {
        val pins = state.pins
        val arr = JSONArray()
        state.apps.sortedBy { a -> pins.indexOf(a.pkg).let { if (it < 0) Int.MAX_VALUE else it } }.forEach {
            arr.put(JSONObject().put("pkg", it.pkg).put("label", it.label).put("pinned", it.pkg in pins).put("banner", it.banner != null))
        }
        JSONObject().put("apps", arr)
    }

    /** The app's banner (or icon) as a PNG, made once per app. */
    fun appIcon(state: LauncherState, pkg: String): ByteArray? {
        iconCache[pkg]?.let { return it }
        val app = onMain { state.apps.firstOrNull { it.pkg == pkg } } ?: return null
        val img = app.banner ?: app.icon ?: return null
        val out = ByteArrayOutputStream()
        runCatching { img.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, out) }.getOrNull() ?: return null
        return out.toByteArray().also { iconCache[pkg] = it }
    }

    fun launch(state: LauncherState, pkg: String): JSONObject = onMain {
        val app = state.apps.firstOrNull { it.pkg == pkg } ?: return@onMain JSONObject().put("error", "That app isn't on the TV any more")
        state.launch(app)
        JSONObject().put("ok", true).put("label", app.label)
    }

    /** Veil's Ambient (the screensaver look) right now: Home first if another app is in front. */
    fun ambient(state: LauncherState): JSONObject {
        dev.veil.launcher.HomeButtonService.instance?.goHome()
        main.postDelayed({ state.startAmbient() }, 900)
        return JSONObject().put("ok", true)
    }

    // ---- Ad blocking: on, off, pause; today's and this week's numbers (NextDNS) ----

    private var stats: Pair<Long, JSONObject>? = null

    /** Quick: on/off/paused right away; the NextDNS numbers (two calls to NextDNS) only when asked for. */
    fun dns(state: LauncherState, b: JSONObject?, post: Boolean, withStats: Boolean = false): JSONObject {
        if (post && b != null) {
            onMain {
                when (b.optString("do")) {
                    "on" -> state.turnDnsOn()
                    "off" -> state.turnDnsOff()
                    "pause" -> state.pauseDns(b.optInt("minutes", 15).coerceIn(1, 24 * 60))
                    else -> Unit
                }
            }
        }
        val j = onMain {
            JSONObject().put("available", state.dnsAvailable).put("on", state.dnsOn).put("busy", state.dnsBusy)
                .put("paused", state.dnsPaused).put("resumeAt", state.dnsResumeAt)
                .put("provider", state.dnsProvider).put("message", state.dnsMessage ?: "")
        }
        if (withStats && NextDnsStats.enabled) {
            val now = SystemClock.elapsedRealtime()
            val s = stats?.takeIf { now - it.first < 60_000 }?.second ?: JSONObject().also { o ->
                NextDnsStats.details()?.let { d ->
                    o.put("today", d.blocked).put("total", d.total).put("encrypted", d.encryptedPct ?: -1)
                    o.put("top", JSONArray().apply { d.topBlocked.take(5).forEach { (n, c) -> put(JSONObject().put("name", n).put("count", c)) } })
                }
                NextDnsStats.weekly()?.let { w ->
                    o.put("week", w.blocked).put("topTracker", w.topTracker ?: "")
                    o.put("days", JSONArray().apply { w.days.forEach { (d, c) -> put(JSONObject().put("day", d).put("count", c)) } })
                }
                stats = now to o
            }
            j.put("stats", s)
        }
        return j
    }

    // ---- Sleep timer: pauses what's playing and puts the TV to sleep ----

    @Volatile private var sleepAt = 0L
    @Volatile private var sleepEndOfShow = false
    private val sleepNow = Runnable { goToSleep() }

    fun sleep(media: RemoteMedia, state: LauncherState?, b: JSONObject?): JSONObject {
        if (b != null) {
            main.removeCallbacks(sleepNow)
            sleepAt = 0; sleepEndOfShow = false
            val minutes = b.optInt("minutes", 0)
            val ms = when {
                b.optBoolean("endOfShow") -> {
                    val t = media.state().optJSONObject("track")
                    val left = t?.let { it.optLong("duration") - it.optLong("position") } ?: 0
                    if (t == null || t.optLong("duration") <= 0 || left <= 0) return JSONObject().put("error", "Nothing with a known length is playing")
                    sleepEndOfShow = true
                    left + 5_000
                }
                minutes > 0 -> minutes.coerceAtMost(600) * 60_000L
                else -> 0L
            }
            if (ms > 0) {
                sleepAt = System.currentTimeMillis() + ms
                main.postDelayed(sleepNow, ms)
                state?.let { s -> main.post { s.showToast("Sleep timer: the TV sleeps in ${(ms / 60_000).coerceAtLeast(1)} min") } }
            } else state?.let { s -> main.post { s.showToast("Sleep timer off") } }
        }
        return JSONObject().put("at", sleepAt).put("endOfShow", sleepEndOfShow)
    }

    private fun goToSleep() {
        sleepAt = 0; sleepEndOfShow = false
        runCatching { CompanionServer.pauseMedia() }
        // Accessibility's "lock screen" turns the screen off; on a TV box that's standby (and HDMI-CEC can turn the TV off).
        main.postDelayed({ dev.veil.launcher.HomeButtonService.instance?.sleep() }, 1_500)
    }

    // ---- Visualizer ----

    private val vizKeys = listOf("sensitivity", "motion", "trails", "glow", "tint", "brightness", "presetSeconds")

    fun viz(context: Context, state: LauncherState, b: JSONObject?): JSONObject {
        if (b != null) onMain {
            when (b.optString("do")) {
                "next" -> VizSettings.skipRequests++
                "reset" -> VizSettings.reset(context)
                "style" -> b.optString("style").takeIf { it == "veil" || it == "viz" }?.let { state.chooseMusicStyle(it) }
                "artLyrics" -> if (state.lyricsMusic != b.optBoolean("value")) state.toggleLyricsMusic() else Unit
                "set" -> {
                    val v = b.optDouble("value").toFloat()
                    when (b.optString("key")) {
                        "sensitivity" -> VizSettings.sensitivity = v.coerceIn(0.25f, 3f)
                        "motion" -> VizSettings.motion = v.coerceIn(0.5f, 2f)
                        "trails" -> VizSettings.trails = v.coerceIn(0f, 1f)
                        "glow" -> VizSettings.glow = v.coerceIn(0f, 1f)
                        "tint" -> VizSettings.tint = v.coerceIn(0f, 1f)
                        "brightness" -> VizSettings.brightness = v.coerceIn(0f, 1f)
                        "presetSeconds" -> VizSettings.presetSeconds = v.coerceIn(10f, 120f)
                        "clean" -> VizSettings.clean = b.optBoolean("value")
                        "lyrics" -> VizSettings.lyrics = b.optBoolean("value")
                    }
                    VizSettings.save(context)
                }
                else -> Unit
            }
        }
        return onMain {
            val o = JSONObject().put("style", state.musicStyle).put("supported", VizSettings.supported(context))
                .put("allowed", state.visualizerAllowed)
                .put("clean", VizSettings.clean).put("lyrics", VizSettings.lyrics).put("artLyrics", state.lyricsMusic)
            val vals = listOf(VizSettings.sensitivity, VizSettings.motion, VizSettings.trails, VizSettings.glow,
                VizSettings.tint, VizSettings.brightness, VizSettings.presetSeconds)
            vizKeys.zip(vals).forEach { (k, v) -> o.put(k, v.toDouble()) }
            o
        }
    }

    // ---- Status and updates ----

    fun status(context: Context, state: LauncherState, b: JSONObject?): JSONObject {
        if (b != null) onMain {
            when (b.optString("do")) {
                "check" -> state.checkForUpdateNow()
                "install" -> state.installUpdate()
                else -> Unit
            }
        }
        if (b?.optString("do") == "check") Thread.sleep(2_500) // GitHub usually answers in a moment
        return onMain {
            val u = state.availableUpdate
            val up = android.os.SystemClock.elapsedRealtime() / 60_000
            val free = runCatching { context.filesDir.usableSpace / 1_000_000 }.getOrDefault(-1)
            JSONObject()
                .put("version", BuildConfig.VERSION_NAME).put("official", BuildConfig.OFFICIAL)
                .put("checking", state.updateChecking).put("lastCheck", state.lastUpdateCheck).put("autoCheck", state.updateCheck)
                .put("update", u?.let { JSONObject().put("title", it.title).put("notes", it.notes).put("canInstall", BuildConfig.OFFICIAL && it.apk != null) })
                .put("tv", android.os.Build.MODEL).put("android", android.os.Build.VERSION.RELEASE)
                .put("uptimeMin", up).put("freeMb", free)
                .put("tracker", if (state.connected) state.service.title else "")
                .put("player", state.playerTitle(state.player))
                .put("adblock", if (!state.dnsAvailable) "unavailable" else if (state.dnsOn) state.dnsProvider else if (state.dnsPaused) "paused" else "off")
                .put("homeHelper", dev.veil.launcher.HomeButtonService.instance != null)
        }
    }

    // ---- Settings backup (the same settings the install scripts carry over: never sign-ins or keys) ----

    fun backup(context: Context): JSONObject = dev.veil.launcher.SettingsTransfer().export(context)
        .put("exported", System.currentTimeMillis()).put("from", BuildConfig.VERSION_NAME)

    /** Restores, then restarts Veil so every screen reads the restored settings. */
    fun restore(context: Context, json: String): JSONObject {
        val root = runCatching { JSONObject(json) }.getOrNull()?.takeIf { it.has("veilSettings") }
            ?: return JSONObject().put("error", "That isn't a Veil settings backup")
        dev.veil.launcher.SettingsTransfer().import(context, root, reopenSetup = false)
        main.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 1_500)
        return JSONObject().put("ok", true)
    }

    // ---- Paired phones and guests ----

    fun phones(me: Phones.Phone, b: JSONObject?): JSONObject {
        when (b?.optString("do")) {
            "forget" -> b.optString("id").takeIf { it != me.id }?.let { Phones.forget(it) }
            "forgetGuests" -> Phones.snapshot().filter { it.guest }.forEach { Phones.forget(it.id) }
        }
        val arr = JSONArray()
        Phones.snapshot().forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("seen", it.seen).put("guest", it.guest)
                .put("expires", it.expires).put("me", it.id == me.id))
        }
        return JSONObject().put("phones", arr)
    }

    /** A QR code as SVG (made on the TV, so the page needs no code from the internet). */
    fun qrSvg(text: String): String {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 2))
        val sb = StringBuilder()
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y)) sb.append("M$x ${y}h1v1h-1z")
        return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${m.width} ${m.height}" shape-rendering="crispEdges">""" +
            """<rect width="100%" height="100%" fill="#fff"/><path d="$sb" fill="#111318"/></svg>"""
    }
}
