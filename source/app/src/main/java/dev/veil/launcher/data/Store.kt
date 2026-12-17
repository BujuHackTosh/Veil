package dev.veil.launcher.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * The Veil Store: open-source TV apps from their own GitHub releases, installed and kept up to date.
 *
 * The list comes from store.json on the public repo's "data" branch. A GitHub Action builds it from
 * store/catalog.json: it checks every new APK once (GitHub's SHA-256, the app's pinned signing key, its package)
 * and reads its version numbers, so the TV never needs GitHub's API. On the TV each download is checked again
 * (SHA-256 + signing key) before Android's installer gets it. Apps the Store installed update silently
 * (Android 12+ allows that for the app that installed them); an app installed some other way asks once, then
 * the Store owns its updates. An app signed with another key (another build of it) is never touched.
 */
object Store {
    private const val TAG = "VeilStore"
    private const val LIST = "https://raw.githubusercontent.com/trbrnt/Veil/data/store.json"
    private const val MAX_AGE = 6 * 3600_000L

    @Immutable
    data class ApkFile(
        val abi: String, val abis: List<String>, val url: String, val sha256: String,
        val size: Long, val versionCode: Long, val versionName: String, val minSdk: Int,
    )

    @Immutable
    data class App(
        val id: String, val name: String, val pkg: String, val category: String, val summary: String,
        val repo: String, val cert: String, val version: String, val released: String, val art: String?,
        val files: List<ApkFile>,
        /** GitHub stars (rounded to 2 digits by the Action); the Store sorts by them. 0 = unknown. */
        val stars: Int = 0,
    )

    enum class State { INSTALL, OPEN, UPDATE, OTHER_BUILD, UNSUPPORTED }

    /** What one app's install is doing right now (absent = nothing). */
    data class Job(val step: String, val progress: Float = -1f, val failed: Boolean = false)

    var apps by mutableStateOf<List<App>>(emptyList())
        private set
    val jobs = mutableStateMapOf<String, Job>()
    /** Bumped when any app is installed, updated or removed, so screens re-read what's installed. */
    var changes by mutableIntStateOf(0)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "veil-store").apply { isDaemon = true } }
    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("store", Context.MODE_PRIVATE)
    private val cacheFile get() = File(app.filesDir, "store.json")

    /** Once, from VeilApplication: the last list, and watching for apps coming and going. */
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        runCatching { apps = parse(cacheFile.readText()) }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package")
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { changes++ }
        }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(r, filter)
    }

    // ---- The list ---------------------------------------------------------------------------------

    /**
     * Fetches the list if it's older than [maxAge] (6 h in the background; opening the Store asks for 30 min, so
     * new apps show up soon) or [force]. It's an ETag request: an unchanged list costs almost nothing. Off the
     * main thread.
     */
    fun refresh(force: Boolean = false, maxAge: Long = MAX_AGE) {
        val now = System.currentTimeMillis()
        if (!force && apps.isNotEmpty() && now - prefs.getLong("checked", 0) < maxAge) return
        loading = true
        try {
            val c = URL(LIST).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", "Veil/1.0")
            if (apps.isNotEmpty()) prefs.getString("etag", null)?.let { c.setRequestProperty("If-None-Match", it) }
            when (val code = c.responseCode) {
                304 -> Unit
                200 -> {
                    val text = c.inputStream.bufferedReader().use { it.readText() }
                    val list = parse(text)
                    if (list.isEmpty()) throw IOException("empty list")
                    cacheFile.writeText(text)
                    apps = list
                    prefs.edit().putString("etag", c.getHeaderField("ETag")).apply()
                }
                else -> throw IOException("HTTP $code")
            }
            c.disconnect()
            prefs.edit().putLong("checked", now).apply()
            error = null
            Log.i(TAG, "list: ${apps.size} apps")
        } catch (e: Exception) {
            Log.w(TAG, "list failed", e)
            if (apps.isEmpty()) error = "Couldn't load the Store. Check the internet connection."
        } finally {
            loading = false
        }
    }

    private fun parse(text: String): List<App> {
        val root = JSONObject(text)
        if (root.optInt("v") != 1) return emptyList()
        val arr = root.getJSONArray("apps")
        return (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                val fs = o.getJSONArray("files")
                App(
                    id = o.getString("id"), name = o.getString("name"), pkg = o.getString("package"),
                    category = o.getString("category"), summary = o.getString("summary"), repo = o.getString("repo"),
                    cert = o.getString("cert").lowercase(), version = o.getString("version"),
                    released = o.optString("released"), art = o.str("art")?.takeIf { it.startsWith("https://") },
                    stars = o.optInt("stars", 0).coerceAtLeast(0),
                    files = (0 until fs.length()).map { j ->
                        val f = fs.getJSONObject(j)
                        val abis = f.optJSONArray("abis")
                        ApkFile(
                            abi = f.getString("abi"),
                            abis = if (abis == null) emptyList() else (0 until abis.length()).map { abis.getString(it) },
                            url = f.getString("url"), sha256 = f.getString("sha256").lowercase(), size = f.getLong("size"),
                            versionCode = f.getLong("versionCode"), versionName = f.optString("versionName"),
                            minSdk = f.optInt("minSdk", 1),
                        )
                    }.filter { it.url.startsWith("https://github.com/") },
                )
            }.getOrNull()
        }
    }

    // ---- What's on this TV ------------------------------------------------------------------------

    /** The APK for this TV: its own CPU type first (in Android's order of preference), else a universal one. */
    fun fileFor(a: App): ApkFile? {
        val fits = a.files.filter { it.minSdk <= Build.VERSION.SDK_INT }
        for (abi in Build.SUPPORTED_ABIS) fits.firstOrNull { it.abi == abi }?.let { return it }
        return fits.firstOrNull { f -> f.abi == "universal" && (f.abis.isEmpty() || f.abis.any { it in Build.SUPPORTED_ABIS }) }
    }

    /**
     * [ours]: the Store installed it (so it may update it silently). [store]: another app store installed it
     * ("Google Play"…), which keeps it up to date itself.
     */
    class Installed(val versionCode: Long, val versionName: String, val sameKey: Boolean, val ours: Boolean, val store: String?)

    private val STORES = mapOf(
        "com.android.vending" to "Google Play",
        "com.amazon.venezia" to "the Amazon Appstore",
        "com.aurora.store" to "Aurora Store",
        "org.fdroid.fdroid" to "F-Droid",
    )

    fun installed(a: App): Installed? {
        val pm = app.packageManager
        val info = runCatching { pm.getPackageInfo(a.pkg, signingFlags()) }.getOrNull() ?: return null
        val by = runCatching {
            if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(a.pkg).installingPackageName
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(a.pkg)
        }.getOrNull()
        return Installed(code(info), info.versionName.orEmpty(), a.cert in certs(info), by == app.packageName, STORES[by])
    }

    /** Android 12+ lets the app that installed an app update it without asking. */
    private val silentPossible get() = Build.VERSION.SDK_INT >= 31

    /** Android asked to confirm an automatic update of this version: don't download it again by itself. */
    private fun refused(a: App) = fileFor(a)?.let { prefs.getLong("refused_${a.id}", -1) == it.versionCode } == true

    fun state(a: App): State {
        val f = fileFor(a) ?: return if (installed(a) != null) State.OPEN else State.UNSUPPORTED
        val i = installed(a) ?: return State.INSTALL
        return when {
            !i.sameKey -> State.OTHER_BUILD
            f.versionCode > i.versionCode -> State.UPDATE
            else -> State.OPEN
        }
    }

    /**
     * Updates waiting for a press: the Store didn't install the app (Android asks once), this TV can't update
     * silently (Android 9-11), or Android asked to confirm. Apps another store keeps up to date don't count.
     */
    fun waiting(): Int = apps.count { a ->
        if (state(a) != State.UPDATE) return@count false
        val i = installed(a) ?: return@count false
        i.store == null && (!i.ours || !silentPossible || refused(a))
    }

    // ---- Installing -------------------------------------------------------------------------------

    fun canInstall() = app.packageManager.canRequestPackageInstalls()

    /** Download, check, install. [silent]: an automatic update; it never pops anything up. */
    fun install(a: App, silent: Boolean = false) {
        val f = fileFor(a) ?: return
        if (jobs[a.id]?.failed == false) return
        jobs[a.id] = Job("Waiting…")
        worker.execute { run(a, f, silent) }
    }

    private fun run(a: App, f: ApkFile, silent: Boolean) {
        val dir = File(app.cacheDir, "store").apply { mkdirs() }
        val apk = File(dir, "${a.id}.apk")
        try {
            if (dir.usableSpace < f.size * 3) throw IOException("Not enough free space on the TV")
            jobs[a.id] = Job("Downloading…", 0f)
            download(f.url, apk, f.size) { p -> jobs[a.id] = Job("Downloading…", p) }
            jobs[a.id] = Job("Checking…")
            if (!f.sha256.equals(sha256(apk), ignoreCase = true)) throw IOException("The download was damaged. Try again")
            val info = app.packageManager.getPackageArchiveInfo(apk.path, signingFlags())
                ?: throw IOException("This isn't an app Android can read")
            if (info.packageName != a.pkg) throw IOException("This file is a different app")
            if (a.cert !in certs(info)) throw IOException("Not signed by ${a.name}'s developer, so it wasn't installed")
            jobs[a.id] = Job("Installing…")
            commit(a, apk, silent, f.versionCode)
        } catch (e: Exception) {
            Log.w(TAG, "${a.id} failed", e)
            jobs[a.id] = Job(e.message ?: "Couldn't install ${a.name}", failed = true)
        } finally {
            apk.delete()
        }
    }

    private fun download(url: String, to: File, size: Long, onProgress: (Float) -> Unit) {
        var c = URL(url).openConnection() as HttpURLConnection
        repeat(5) {
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "Veil/1.0")
            val code = c.responseCode
            if (code in 300..399) {
                val next = c.getHeaderField("Location") ?: throw IOException("Bad redirect")
                c.disconnect()
                if (!next.startsWith("https://")) throw IOException("Insecure redirect")
                c = URL(next).openConnection() as HttpURLConnection
            } else {
                if (code != 200) throw IOException("GitHub returned $code. Try again later")
                c.inputStream.use { input ->
                    to.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024); var done = 0L; var shown = -1
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            done += n
                            if (done > size + 1024) throw IOException("The download is bigger than expected")
                            out.write(buf, 0, n)
                            val pct = (done * 100 / size.coerceAtLeast(1)).toInt()
                            if (pct != shown) { shown = pct; onProgress(pct / 100f) }
                        }
                    }
                }
                c.disconnect()
                return
            }
        }
        throw IOException("Too many redirects")
    }

    private fun commit(a: App, apk: File, silent: Boolean, code: Long) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(a.pkg)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 26) setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val intent = Intent(app, Receiver::class.java).putExtra("id", a.id).putExtra("silent", silent).putExtra("code", code)
            val pi = PendingIntent.getBroadcast(
                app, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
            )
            s.commit(pi.intentSender)
        }
    }

    /** Android reports each install here. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getStringExtra("id") ?: return
            val name = apps.firstOrNull { it.id == id }?.name ?: "the app"
            when (val s = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    if (intent.getBooleanExtra("silent", false)) {
                        // An automatic update that Android wants confirmed (e.g. an app made for old Android):
                        // leave it for a press in the Store, and don't download this version again by itself.
                        prefs.edit().putLong("refused_$id", intent.getLongExtra("code", -1)).apply()
                        Log.i(TAG, "$id: Android wants the update confirmed; waiting for a press")
                        jobs.remove(id); changes++
                        return
                    }
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    jobs[id] = Job("Confirm on the screen")
                    confirm?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }
                PackageInstaller.STATUS_SUCCESS -> { jobs.remove(id); changes++; Log.i(TAG, "$id installed") }
                else -> {
                    Log.w(TAG, "$id: status $s ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    if (s == PackageInstaller.STATUS_FAILURE_ABORTED) jobs.remove(id)
                    else jobs[id] = Job(
                        if (s == PackageInstaller.STATUS_FAILURE_STORAGE) "Not enough free space on the TV"
                        else "Android couldn't install $name", failed = true,
                    )
                    changes++
                }
            }
        }
    }

    /**
     * Automatic updates: every app the Store installed that has a newer version, one at a time, never the app
     * that's playing something right now. Call off the main thread, while Veil is in front.
     */
    fun autoUpdate(playingPkg: String?) {
        // Android 9-11 asks before every update: those wait for a press in the Store (the button shows a dot).
        if (!silentPossible || !prefs.getBoolean("auto", true) || !canInstall()) return
        apps.filter {
            it.pkg != playingPkg && jobs[it.id] == null && state(it) == State.UPDATE &&
                installed(it)?.ours == true && !refused(it)
        }
            .forEach { Log.i(TAG, "auto-update ${it.id}"); install(it, silent = true) }
    }

    var autoUpdates: Boolean
        get() = prefs.getBoolean("auto", true)
        set(v) { prefs.edit().putBoolean("auto", v).apply(); changes++ }

    fun clearFailed(a: App) { if (jobs[a.id]?.failed == true) jobs.remove(a.id) }

    // ---- Opening and removing ---------------------------------------------------------------------

    fun open(context: Context, a: App): Boolean {
        val pm = context.packageManager
        val i = pm.getLeanbackLaunchIntentForPackage(a.pkg) ?: pm.getLaunchIntentForPackage(a.pkg) ?: return false
        return runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    /** Android's own "Uninstall?" window. */
    fun remove(context: Context, a: App) = runCatching {
        @Suppress("DEPRECATION")
        context.startActivity(Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:${a.pkg}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    // ---- Helpers ----------------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun signingFlags() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    /** SHA-256 of each signing certificate (the current signer and, after a key rotation, its history). */
    @Suppress("DEPRECATION")
    private fun certs(i: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) i.signingInfo?.let {
            if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory
        } else i.signatures
        return sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun code(i: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else i.versionCode.toLong()

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { val b = ByteArray(64 * 1024); while (true) { val n = it.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
