package dev.veil.installer

import android.content.Context
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File

enum class Mode { INSTALL, REMOVE }
enum class Screen { START, PREPARE, PAIR, LEGACY, CONNECTING, REPORT, WORK, DONE, FAILED, SETUP, FINISHED }
enum class StepKind { DONE, INFO, WARN }

data class Step(val text: String, val kind: StepKind = StepKind.DONE)
data class Question(val text: String, val yes: String, val no: String, val defaultYes: Boolean, val answer: CompletableDeferred<Boolean>)
data class TvInfo(
    val brand: String, val manufacturer: String, val model: String, val device: String,
    val android: String, val sdk: Int, val id: String, val title: String, val subtitle: String, val size: String,
) {
    val key get() = "$brand|$model|$device".lowercase()
    val name get() = Names.pretty(brand, manufacturer, model, device)
}

data class Ui(
    val screen: Screen = Screen.START,
    val mode: Mode = Mode.INSTALL,
    val pairWith: Found? = null,
    val busy: String? = null,            // what's happening right now (with a spinner)
    val progress: Float? = null,         // download / install progress
    val note: String? = null,            // a hint or a soft error on the current screen
    val tv: TvInfo? = null,
    val known: Pair<String, Int>? = null,
    val steps: List<Step> = emptyList(),
    val question: Question? = null,
    val setupUrl: String? = null,
    val finished: List<String> = emptyList(),
    val reportSent: Boolean = false,
    val setupComplete: Boolean = false,  // Veil's setup screen on the TV closed (finished on the phone)
    val companion: Boolean = false,      // this phone was just paired as the TV's companion (remote)
    val failure: String? = null,
)

/** The installer's flow, the same steps as install.ps1. The UI only shows [ui] and calls the functions below. */
class Installer(private val context: Context) {
    val ui = MutableStateFlow(Ui())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pkg = "dev.veil.launcher"
    private val a11y = "$pkg/$pkg.HomeButtonService"
    private val adb get() = Adb.get(context)
    private var job: Job? = null
    private var report: JSONObject? = null
    private var stage = "download"
    private var kind = "install"
    private var failText = ""

    private fun set(f: (Ui) -> Ui) {
        val before = ui.value
        ui.update(f)
        val now = ui.value
        if (now.screen != before.screen || now.busy != before.busy || now.note != before.note)
            Trace.add("ui: ${now.screen}${now.busy?.let { " · $it" } ?: ""}${now.note?.let { " · note: $it" } ?: ""}")
        if (now.steps.size > before.steps.size) now.steps.drop(before.steps.size).forEach { Trace.add("step: ${it.text}") }
        if (now.failure != null && now.failure != before.failure) Trace.add("failure: ${now.failure}")
    }
    private fun done(text: String, kind: StepKind = StepKind.DONE) = set { it.copy(steps = it.steps + Step(text, kind), busy = null, progress = null) }
    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
    private suspend fun sh(cmd: String, limitSeconds: Long = 20, quiet: Boolean = false) = io { adb.sh(cmd, limitSeconds, quiet) }

    private suspend fun ask(text: String, yes: String = "Yes", no: String = "No", defaultYes: Boolean = true): Boolean {
        val q = Question(text, yes, no, defaultYes, CompletableDeferred())
        set { it.copy(question = q, busy = null) }
        val answer = q.answer.await()
        set { it.copy(question = null) }
        return answer
    }

    /** Set once a connection is handed over to "Reading the TV", so two connect paths can't both start it. */
    private val handedOver = java.util.concurrent.atomic.AtomicBoolean(false)

    private class Stop(message: String) : Exception(message)
    private fun fail(text: String): Nothing { failText = text; throw Stop(text) }

    // ---- Navigation ----

    fun start(mode: Mode) = set { Ui(screen = Screen.PREPARE, mode = mode) }
    fun back() {
        job?.cancel()
        handedOver.set(false)
        set { s -> when (s.screen) {
            Screen.PREPARE -> Ui()
            Screen.PAIR, Screen.LEGACY, Screen.CONNECTING -> s.copy(screen = Screen.PREPARE, busy = null, note = null, pairWith = null)
            else -> s
        } }
    }
    private var setupWatch: Job? = null

    /**
     * Veil's phone setup page, shown inside this app. Meanwhile this asks Veil every few seconds whether its
     * setup screen is still open on the TV (like install.ps1); when it closes, setup is finished.
     */
    fun openSetup() {
        if (ui.value.setupUrl == null) return
        set { it.copy(screen = Screen.SETUP) }
        setupWatch?.cancel()
        setupWatch = scope.launch {
            while (true) {
                delay(2500)
                val reply = runCatching { sh("am broadcast -f 0x20 -n $pkg/.SettingsTransfer -a $pkg.SETUP_URL", 10) }
                    .getOrElse { Trace.error("setup check failed (stopped checking)", it); return@launch }
                if ("result=1" !in reply) { finishSetup(complete = true); return@launch }
            }
        }
    }

    /** Back from the setup page to the "set up Veil" screen. */
    fun leaveSetup() { setupWatch?.cancel(); set { it.copy(screen = Screen.DONE) } }

    /** Setup finished on the TV, or "Done" was tapped: the congratulations screen. */
    fun finishSetup(complete: Boolean = false) {
        setupWatch?.cancel()
        set { it.copy(screen = Screen.FINISHED, setupComplete = complete || it.setupComplete) }
    }

    fun restart() { job?.cancel(); setupWatch?.cancel(); handedOver.set(false); Adb.reset(); report = null; set { Ui() } }

    /** "The TV shows a pairing code": look for it on the Wi-Fi; at the same time, try a TV this phone paired with before. */
    fun findTv() {
        set { it.copy(screen = Screen.PAIR, pairWith = null, note = null, busy = "Looking for the TV on your Wi-Fi") }
        job?.cancel()
        handedOver.set(false)
        job = scope.launch {
            // The TV showing a pairing code (null: none found in time).
            val showing = CompletableDeferred<Found?>()
            launch {
                val found = withTimeoutOrNull(20_000) { Discovery.find(context, Discovery.PAIRING).first() }
                showing.complete(found)
                if (found == null) set { it.copy(busy = null, note = "Couldn't find the TV. Is this phone on the same Wi-Fi? You can also type the address shown under the pairing code.") }
                else set { it.copy(busy = null, pairWith = found) }
            }
            // Paired before (an update, or Remove): connect straight away.
            launch known@{
                val known = withTimeoutOrNull(8_000) { Discovery.find(context, Discovery.CONNECT).first() } ?: return@known
                Trace.add("paired before? trying ${known.address}")
                val ok = runCatching { io { adb.connectTo(known.host, known.port) } }
                    .onFailure { Trace.error("  connect (paired before) failed", it) }.getOrDefault(false)
                Trace.add("  connect (paired before) = $ok, screen ${ui.value.screen}")
                if (!ok) return@known
                // With two TVs at home, the one paired before may not be the one the person is setting up: the
                // TV showing the pairing code decides. (Its code shows up within seconds; none at all means the
                // person went straight here with the TV paired before.)
                val shown = withTimeoutOrNull(6_000) { showing.await() }
                if (shown != null && shown.host != known.host) {
                    Trace.add("  ${known.address} was paired before, but the TV showing the code is ${shown.host}: using that one")
                    return@known
                }
                if (ui.value.screen == Screen.PAIR) onConnected()
            }
        }
    }

    fun manualAddress(address: String) {
        val m = Regex("""^\s*([0-9.]+):(\d+)\s*$""").find(address)
        if (m == null) { set { it.copy(note = "Type it like 192.168.x.x:37123") }; return }
        set { it.copy(pairWith = Found("TV", m.groupValues[1], m.groupValues[2].toInt()), note = null) }
    }

    fun pair(code: String) {
        val target = ui.value.pairWith ?: return
        job?.cancel()
        job = scope.launch {
            set { it.copy(busy = "Pairing", note = null) }
            Trace.add("pairing with ${target.address}")
            val ok = runCatching { io { adb.pairWith(target.host, target.port, code) } }
                .onFailure { Trace.error("  pair failed", it) }.getOrDefault(false)
            Trace.add("  pair = $ok")
            if (!ok) {
                set { it.copy(busy = null, note = "That code didn't work. Check the code on the TV (it changes if the pairing screen was reopened).") }
                return@launch
            }
            set { it.copy(screen = Screen.CONNECTING, busy = "Connecting", steps = listOf(Step("Paired with the TV"))) }
            // The TV announces its debugging port once paired (the same address, a different port).
            val conn = withTimeoutOrNull(15_000) { Discovery.find(context, Discovery.CONNECT).first { it.host == target.host } }
            if (conn == null) { set { it.copy(screen = Screen.PAIR, busy = null, note = "Paired, but the TV didn't show up. Go back to the Wireless debugging screen on the TV and try again.") }; return@launch }
            Trace.add("connecting to ${conn.address}")
            val connected = runCatching { io { adb.connectTo(conn.host, conn.port) } }.onFailure { Trace.error("  connect failed", it) }
            Trace.add("  connect = ${connected.getOrNull()}, isConnected=${runCatching { adb.isConnected }.getOrNull()}")
            if (connected.getOrDefault(false)) onConnected()
            else set { it.copy(screen = Screen.PAIR, busy = null, note = "Couldn't connect: ${connected.exceptionOrNull()?.message ?: "the TV refused"}") }
        }
    }

    /** Older TVs (USB / Network / ADB debugging on port 5555): the TV asks "Allow debugging?". */
    fun legacy() = set { it.copy(screen = Screen.LEGACY, note = null) }
    fun connectLegacy(ip: String) {
        val host = ip.trim().substringBefore(":")
        if (!Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host)) { set { it.copy(note = "Type the TV's IP address, like 192.168.x.x") }; return }
        job?.cancel()
        handedOver.set(false)
        job = scope.launch {
            set { it.copy(screen = Screen.CONNECTING, busy = "Look at the TV: tick 'Always allow' and choose Allow", note = null) }
            val r = runCatching { io { adb.connectTo(host, 5555, timeoutSeconds = 90) } }.onFailure { Trace.error("  connect 5555 failed", it) }
            if (r.getOrDefault(false)) onConnected()
            else set { it.copy(screen = Screen.LEGACY, busy = null, note = "Couldn't connect to $host. Is debugging on, and is this phone on the same Wi-Fi?") }
        }
    }

    // ---- Connected ----

    /**
     * Stops the search/pairing task (the caller runs inside it) and reads the TV in a new one. Calling
     * [connected] directly from that task would cancel itself and stop at "Reading the TV".
     */
    private fun onConnected() {
        if (!handedOver.compareAndSet(false, true)) { Trace.add("connected again: already reading the TV"); return }
        Trace.add("connected: reading the TV (phone Android ${android.os.Build.VERSION.RELEASE}, app ${BuildConfig.VERSION_NAME})")
        job?.cancel()
        job = scope.launch {
            try { connected() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) {
                Trace.error("reading the TV failed", e)
                set { it.copy(screen = Screen.FAILED, busy = null, failure = "Connected, but couldn't read the TV: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private suspend fun connected() {
        set { it.copy(screen = Screen.CONNECTING, busy = "Reading the TV") }
        val tv = io {
            fun p(k: String) = adb.sh("getprop $k")
            val brand = Names.clean(p("ro.product.brand")); val manufacturer = Names.clean(p("ro.product.manufacturer"))
            val model = Names.clean(p("ro.product.model")); val device = Names.clean(p("ro.product.device"))
            val rel = p("ro.build.version.release")
            val android = Regex("""^\d{1,2}(\.\d{1,2}){0,2}""").find(rel)?.value ?: "0"
            val sdk = p("ro.build.version.sdk").toIntOrNull() ?: 0
            val pretty = Names.pretty(brand, manufacturer, model, device)
            // The TV's own name ("Sam's TV") and its ID stay out of the shared log.
            val nm = adb.sh("settings get global device_name", quiet = true).takeIf { it.isNotBlank() && it != "null" && it != pretty }
            val size = Regex("""(\d+)x(\d+)""").find(adb.sh("wm size"))?.let { "${it.groupValues[1]}×${it.groupValues[2]}" } ?: ""
            TvInfo(brand, manufacturer, model, device, android, sdk, adb.sh("settings get secure android_id", quiet = true),
                nm ?: pretty, if (nm != null) pretty else "", size)
        }
        if (tv.sdk in 1..27) { set { it.copy(screen = Screen.FAILED, failure = "Veil needs Android 9 or newer; this TV has Android ${tv.android}.", tv = tv) }; return }
        if (ui.value.mode == Mode.REMOVE) {
            set { it.copy(tv = tv, screen = Screen.WORK, steps = it.steps + Step("Connected to ${tv.name}")) }
            job = scope.launch { guarded { remove(tv) } }
        } else {
            val known = io { Net.knownTv(tv.key) }
            set { it.copy(tv = tv, known = known, screen = Screen.REPORT, busy = null, steps = it.steps + Step("Connected to ${tv.name}")) }
        }
    }

    /** The answer to "Send an anonymous install report?", then the install. */
    fun reportChoice(send: Boolean) {
        val tv = ui.value.tv ?: return
        report = if (!send) null else JSONObject().apply {
            put("v", 1); put("tv", reportId(tv.id)); put("brand", tv.brand); put("manufacturer", tv.manufacturer)
            put("model", tv.model); put("device", tv.device); put("android", tv.android); put("sdk", tv.sdk)
            put("veil", "test"); put("os", "android"); put("kind", "install"); put("result", "ok"); put("stage", "done")
            put("error", ""); put("started", false); put("home_direct", false)
        }
        set { it.copy(screen = Screen.WORK) }
        job = scope.launch { guarded { install(tv) } }
    }

    /** A random number for this TV, made up here and kept on this phone (not taken from the TV). */
    private fun reportId(tvId: String): String {
        val f = File(context.filesDir, "tv-report-${tvId.filter { it.isLetterOrDigit() }}.txt")
        f.takeIf { it.exists() }?.readText()?.trim()?.takeIf { Regex("^[a-f0-9]{32}$").matches(it) }?.let { return it }
        return java.util.UUID.randomUUID().toString().replace("-", "").also { f.writeText(it) }
    }

    private suspend fun sendReport(result: String, error: String = "", started: Boolean = false, homeDirect: Boolean = false): Boolean {
        val r = report ?: return false
        report = null // once per run
        r.put("kind", kind); r.put("result", result); r.put("error", error)
        r.put("stage", if (result == "ok") "done" else stage); r.put("started", started); r.put("home_direct", homeDirect)
        return io { Net.sendReport(r) }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try { block() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) {
            Trace.error("install/remove stopped", e)
            val stopped = e is Stop
            val text = if (stopped) e.message ?: "Stopped." else "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
            val code = when {
                !stopped -> "unexpected"
                Regex("INSTALL_FAILED_[A-Z_]+").containsMatchIn(failText) -> Regex("INSTALL_FAILED_[A-Z_]+").find(failText)!!.value
                failText.startsWith("Stopped") -> "said-no"
                "checksum" in failText -> "checksum"
                "no Veil release" in failText || "no APK" in failText -> "no-release"
                failText.startsWith("Installing failed") -> "install-failed"
                else -> "failed"
            }
            val sent = sendReport(if (code == "said-no") "stopped" else "failed", code)
            set { it.copy(screen = Screen.FAILED, failure = text, busy = null, progress = null, question = null, reportSent = sent) }
        }
    }

    // ---- Install (install.ps1: Install-Veil) ----

    private suspend fun install(tv: TvInfo) {
        stage = "download"
        set { it.copy(busy = "Getting the latest Veil from GitHub") }
        val rel = runCatching { io { Net.latestVeil() } }.getOrElse { fail(it.message ?: "Couldn't reach GitHub.") }
        report?.put("veil", rel.tag)
        val apk = File(context.cacheDir, rel.name)
        set { it.copy(busy = "Downloading Veil ${rel.tag}", progress = 0f) }
        runCatching { io { Net.download(rel, apk) { p -> set { it.copy(progress = p) } } } }.getOrElse { fail(it.message ?: "Downloading Veil failed.") }
        done("Downloaded Veil ${rel.tag} · checksum verified")

        stage = "backup"
        backup(tv)
        val installed = sh("pm list packages $pkg").lines().any { it.trim() == "package:$pkg" }
        kind = if (installed) "update" else "install"
        stage = "install"
        if (!ask(if (installed) "Update Veil on the TV to ${rel.tag}?" else "Install Veil ${rel.tag} on the TV?")) fail("Stopped. Nothing was installed.")

        var expectSetup = !installed
        set { it.copy(busy = "Installing Veil", progress = 0f) }
        var out = io { adb.install(apk, true) { p -> set { it.copy(progress = p) } } }
        if ("INSTALL_FAILED_UPDATE_INCOMPATIBLE" in out || "signatures do not match" in out) {
            done("This TV has a Veil that was built on another computer. It has to be replaced.", StepKind.WARN)
            val settings = exportSettings(tv)
            if (settings != null) done("Saved its settings (sign-ins and API keys stay private: you reconnect them on your phone)")
            else done("That Veil is too old to save its settings; you'll pick them again on your phone.", StepKind.INFO)
            if (!ask("Replace it with the official Veil?")) fail("Stopped. The old Veil is still installed.")
            set { it.copy(busy = "Removing the old Veil") }
            sh("pm uninstall $pkg", SLOW)
            set { it.copy(busy = "Installing Veil", progress = 0f) }
            out = io { adb.install(apk, false) { p -> set { it.copy(progress = p) } } }
            expectSetup = true
            if ("Success" !in out) fail("Installing failed: $out")
            if (settings != null && importSettings(settings)) done("Settings restored")
        } else if ("INSTALL_FAILED_VERSION_DOWNGRADE" in out) {
            done("This TV already has a newer Veil")
        } else if ("Success" !in out) {
            fail("Installing failed: $out")
        }
        done("Veil is installed")
        apk.delete()

        stage = "setup"
        set { it.copy(busy = "Setting things up") }
        sh("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")
        sh("pm grant $pkg android.permission.RECORD_AUDIO")
        sh("appops set $pkg REQUEST_INSTALL_PACKAGES allow")
        sh("cmd notification allow_listener $pkg/$pkg.MediaListener")
        done("Permissions · ad blocking, visualizer, now playing, updates")
        val list = sh("settings get secure enabled_accessibility_services")
        if (a11y !in list) sh("settings put secure enabled_accessibility_services ${if (list.isBlank() || list == "null") a11y else "$list:$a11y"}")
        sh("settings put secure accessibility_enabled 1")
        done("Home button helper")
        if (tv.sdk >= 29) sh("cmd role add-role-holder --user 0 android.app.role.HOME $pkg", SLOW)
        sh("cmd package set-home-activity --user 0 $pkg/.MainActivity", SLOW)
        sh("settings put secure screensaver_components $pkg/$pkg.VeilDream")
        done("Home screen and screensaver")
        val homeDirect = pkg in sh("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
        if (!homeDirect) done("This TV opens its own home screen first; Veil takes over when you press Home (a short flash is normal).", StepKind.INFO)
        // Open Veil on its phone setup screen (every install from here, updates included).
        val setupAsked = "result=1" in sh("am broadcast -f 0x20 -n $pkg/.SettingsTransfer -a $pkg.OPEN_SETUP", 45)
        sh("am start -a android.intent.action.MAIN -c android.intent.category.HOME", SLOW)
        set { it.copy(busy = "Waiting for Veil to open on the TV") }
        val url = setupUrl(if (expectSetup || setupAsked) 12_000 else 4_000)
        val started = url != null || sh("pidof $pkg").isNotBlank()
        val sent = sendReport("ok", "", started, homeDirect)
        // This phone becomes the TV's remote right away: no QR code or pairing code to deal with later.
        val companion = started && runCatching { pairCompanion() }.onFailure { Trace.error("companion pairing failed", it) }.getOrDefault(false)
        if (companion) done("This phone is now a remote for the TV")
        // With a setup address, setting Veil up on this phone is the next step; otherwise straight to the end.
        val next = when {
            url != null -> emptyList()
            expectSetup || setupAsked -> listOf("Look at your TV: scan the code on the screen with your phone to finish setting Veil up.")
            else -> listOf("Your settings and sign-ins are as they were. To change them: Veil menu > Set up from your phone.")
        }
        set { it.copy(screen = if (url != null) Screen.DONE else Screen.FINISHED, busy = null, progress = null,
            setupUrl = url, reportSent = sent, finished = next, companion = companion) }
    }

    /** Where Veil's phone companion answers on the connected TV ("http://host:port/") and the TV's ID, or null. */
    private suspend fun companionAt(waitMs: Long): Pair<String, String>? {
        val host = adb.host ?: return null
        val end = System.currentTimeMillis() + waitMs
        while (true) {
            // 8730, or the next free port up to 8736 (CompanionServer.PORTS).
            for (port in 8730..8736) {
                val url = "http://$host:$port/"
                io { companionIdAt(url) }?.let { return url to it }
            }
            if (System.currentTimeMillis() >= end) return null
            delay(1000)
        }
    }

    /**
     * Pairs this phone with Veil's companion over ADB (`PAIR_COMPANION`, ADB-only), so the app opens straight to
     * the remote. Skipped when the app is already paired: with this TV (and the TV still knows it: no second
     * token piling up on updates), or with another TV, which it keeps (the app follows one TV; "Pair with a
     * different TV" in its settings switches). Returns true when it paired now.
     */
    private suspend fun pairCompanion(): Boolean {
        set { it.copy(busy = "Making this phone a remote for the TV") }
        val (url, id) = companionAt(10_000) ?: run { Trace.add("companion: not answering (Veil too old?)"); return false }
        val tvId = id.takeIf { it != COMPANION_LEGACY }
        CompanionActivity.token(context)?.let { token ->
            val mine = CompanionActivity.tvId(context)
            if (mine == null || tvId == null || mine != tvId) { Trace.add("companion: the app is paired with another TV; kept"); return false }
            if (io { companionKnows(url, token) } != false) {
                CompanionActivity.rememberUrl(context, url)
                Trace.add("companion: already paired with this TV")
                return false
            }
            Trace.add("companion: this TV forgot the phone; pairing again")
        }
        val name = (Build.MODEL ?: "").trim().takeIf { it.length > 1 }?.take(40) ?: "Android phone"
        val reply = sh("am broadcast -f 0x20 -n $pkg/.SettingsTransfer -a $pkg.PAIR_COMPANION --es name ${quote(name)}", 20, quiet = true)
        val token = Regex("""result=1, data="([A-Za-z0-9_-]{20,100})"""").find(reply)?.groupValues?.get(1)
            ?: run { Trace.add("companion: Veil didn't pair the phone"); return false }
        CompanionActivity.rememberTv(context, url, tvId, token)
        Trace.add("companion: paired this phone")
        return true
    }

    /** The phone setup address, asked from Veil while its setup screen is open (only ADB may ask). */
    private suspend fun setupUrl(waitMs: Long): String? {
        val end = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < end) {
            val reply = sh("am broadcast -f 0x20 -n $pkg/.SettingsTransfer -a $pkg.SETUP_URL")
            Regex("""result=1, data="(http[^"]+)"""").find(reply)?.let { return it.groupValues[1] }
            delay(900)
        }
        return null
    }

    // ---- Backups (install.ps1: Backup-Tv, Read-Backup) ----

    /** Time limit for commands that can take a while on slow TVs (uninstalling, changing the Home app). */
    private val SLOW = 90L

    private fun backupFile(tv: TvInfo) = File(context.filesDir, "tv-backup-${tv.id.filter { it.isLetterOrDigit() }}.txt")

    private suspend fun stockHome(): String? = sh("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
        .lines().map { it.trim() }
        .firstOrNull { Regex("""^[\w.]+/[\w.$]+$""").matches(it) && pkg !in it && !Regex("(?i)setup|recovery|fallback").containsMatchIn(it) }

    /**
     * A copy of the backup also lives on the TV, in a folder only ADB can reach that stays when Veil is removed,
     * so Remove can restore the TV from any phone or computer, not only the one that installed Veil. The same
     * file and format as install.ps1 and install.sh.
     */
    private val TV_BACKUP = "/data/local/tmp/veil-backup.txt"

    /** Ad blocking that Veil itself turned on (AdGuard DNS, or a NextDNS profile). */
    private val VEIL_DNS = Regex("""dns\.adguard-dns\.com|[A-Za-z0-9]+\.dns\.nextdns\.io""")

    private fun parseBackup(text: String): Map<String, String>? = text.lines()
        .mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        .takeIf { "private_dns_mode" in it }

    private suspend fun readTvBackup(): String? = sh("cat $TV_BACKUP 2>/dev/null", quiet = true).takeIf { parseBackup(it) != null }

    private suspend fun saveOnTv(text: String) {
        val lines = text.lines().filter { it.isNotBlank() }.joinToString(" ") { quote(it) }
        sh("printf '%s\\n' $lines > $TV_BACKUP", quiet = true)
    }

    /** One argument for the TV's shell, exactly as written (spaces, $ and quotes included). */
    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private suspend fun backup(tv: TvInfo) {
        val f = backupFile(tv)
        if (f.exists()) {
            if (readTvBackup() == null) saveOnTv(f.readText()) // saved before the TV kept its own copy
            done("The TV's original settings are saved (from an earlier run)"); return
        }
        readTvBackup()?.let {
            f.writeText(it)
            done("The TV's original settings are saved (on the TV, from an earlier install)"); return
        }
        set { it.copy(busy = "Saving the TV's settings") }
        var homeRole = if (tv.sdk >= 29) sh("cmd role get-role-holders --user 0 android.app.role.HOME") else ""
        var resolved = sh("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME").lines().lastOrNull()?.trim() ?: ""
        var saver = sh("settings get secure screensaver_components")
        var a11yList = sh("settings get secure enabled_accessibility_services")
        var a11yOn = sh("settings get secure accessibility_enabled")
        var dnsMode = sh("settings get global private_dns_mode")
        var dnsHost = sh("settings get global private_dns_specifier")
        // An older Veil is already set up: record the TV's own values instead of Veil's.
        val stock = stockHome()
        if (pkg in homeRole && stock != null) homeRole = stock.substringBefore("/")
        if (pkg in resolved && stock != null) resolved = stock
        if (pkg in saver) saver = "null"
        a11yList = a11yList.split(":").filter { it.isNotBlank() && it != "null" && it != a11y }.joinToString(":")
        if (a11yList.isEmpty()) { a11yList = "null"; a11yOn = "0" }
        if (sh("pm list packages $pkg").contains("package:") && dnsMode == "hostname" && Regex("adguard-dns|nextdns").containsMatchIn(dnsHost)) {
            dnsMode = "opportunistic"; dnsHost = "null" // Veil's own ad blocking was on
        }
        val text = listOf(
            "model=${sh("getprop ro.product.model")}", "home_role=$homeRole", "home_activity=$resolved",
            "screensaver_components=$saver", "enabled_accessibility_services=$a11yList", "accessibility_enabled=$a11yOn",
            "private_dns_mode=$dnsMode", "private_dns_specifier=$dnsHost",
        ).joinToString("\n")
        f.writeText(text)
        saveOnTv(text)
        done("Saved the TV's current settings, so everything can be undone")
    }

    /** This phone's backup of the TV, else the copy on the TV itself. */
    private suspend fun readBackup(tv: TvInfo): Map<String, String>? =
        backupFile(tv).takeIf { it.exists() }?.readText()?.let { parseBackup(it) } ?: readTvBackup()?.let { parseBackup(it) }

    private suspend fun exportSettings(tv: TvInfo): File? {
        if ("result=1" !in sh("am broadcast -f 0x20 -n $pkg/.SettingsTransfer -a $pkg.EXPORT_SETTINGS", 45)) return null
        val json = sh("cat /sdcard/Android/data/$pkg/files/veil-settings.json", quiet = true)
        sh("rm /sdcard/Android/data/$pkg/files/veil-settings.json")
        if ("veilSettings" !in json) return null
        return File(context.filesDir, "veil-settings-${tv.id.filter { it.isLetterOrDigit() }}.json").apply { writeText(json) }
    }

    private suspend fun importSettings(file: File): Boolean {
        val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        return "result=1" in sh("am broadcast -f 0x20 -n $pkg/.SettingsTransfer -a $pkg.IMPORT_SETTINGS --es b64 $b64", 45, quiet = true)
    }

    // ---- Remove (install.ps1: Remove-Veil) ----

    private suspend fun remove(tv: TvInfo) {
        val bk = readBackup(tv)
        if (bk == null) done("No saved settings for this TV. Veil's own changes are undone; the rest stays as it is.", StepKind.WARN)
        if (!ask("Remove Veil and restore the TV's original settings?", defaultYes = false)) fail("Stopped. Nothing was changed.")
        set { it.copy(busy = "Restoring the TV") }
        if (bk != null) {
            bk["home_role"]?.takeIf { it.isNotBlank() && tv.sdk >= 29 }?.let { sh("cmd role add-role-holder --user 0 android.app.role.HOME $it") }
            bk["home_activity"]?.takeIf { "/" in it }?.let { sh("cmd package set-home-activity --user 0 $it") }
            val saver = bk["screensaver_components"]
            if (!saver.isNullOrBlank() && saver != "null") sh("settings put secure screensaver_components $saver") else sh("settings delete secure screensaver_components")
            for (k in listOf("private_dns_mode", "private_dns_specifier")) {
                val v = bk[k]
                if (!v.isNullOrBlank() && v != "null") sh("settings put global $k $v") else sh("settings delete global $k")
            }
        } else {
            // Nothing saved anywhere: undo what is clearly Veil's (its ad blocking, its screensaver), so the TV
            // isn't left filtering through Veil's DNS with no Veil to switch it off.
            if (sh("settings get global private_dns_mode") == "hostname" && VEIL_DNS.matches(sh("settings get global private_dns_specifier"))) {
                sh("settings put global private_dns_mode opportunistic")
                sh("settings delete global private_dns_specifier")
            }
            if (pkg in sh("settings get secure screensaver_components")) sh("settings delete secure screensaver_components")
        }
        val left = sh("settings get secure enabled_accessibility_services").split(":").filter { it.isNotBlank() && it != "null" && it != a11y }.joinToString(":")
        if (left.isNotEmpty()) sh("settings put secure enabled_accessibility_services $left")
        else { sh("settings delete secure enabled_accessibility_services"); sh("settings put secure accessibility_enabled 0") }
        sh("cmd notification disallow_listener $pkg/$pkg.MediaListener")
        set { it.copy(busy = "Removing Veil") }
        // The app's companion pairing with this TV goes with Veil (its tokens live in Veil).
        val mine = CompanionActivity.tvId(context)
        if (mine != null && runCatching { companionAt(0) }.getOrNull()?.second == mine) {
            CompanionActivity.forgetTv(context)
            Trace.add("companion: forgot this TV")
        }
        sh("pm uninstall $pkg", SLOW)
        sh("am start -a android.intent.action.MAIN -c android.intent.category.HOME", SLOW)
        done("Veil is removed and the TV's settings are back")
        set { it.copy(screen = Screen.DONE, busy = null, finished = listOf("The TV's own home screen is back. You can turn off Wireless debugging on the TV.")) }
    }

    fun answer(yes: Boolean) { ui.value.question?.answer?.complete(yes) }

    companion object {
        val phoneAndroid: Int get() = Build.VERSION.SDK_INT
    }
}
