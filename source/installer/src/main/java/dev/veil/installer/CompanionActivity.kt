package dev.veil.installer

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL

/**
 * Veil's phone companion (the page Veil serves on the TV), full screen in this app, and the target of "Share
 * to TV" (via [ShareActivity]). The TV is found on the Wi-Fi by the service Veil announces (_veil._tcp), so a
 * changed TV address doesn't matter. Pairing and everything else is the page's; the page tells the app when
 * it's paired (then the app opens straight here), its colour (for the system bars), and when to open the
 * installer (from its settings).
 */
class CompanionActivity : ComponentActivity() {
    private var shared by mutableStateOf<String?>(null)
    /** Counts shares, so the same link shared twice is still sent twice (and a rotation sends nothing). */
    private var shareSeq by mutableIntStateOf(0)
    private var bg by mutableStateOf(Color(0xFF15171C))

    // A WebView can't pick or save files by itself: the page's "Add photos", "Restore" and "Save a backup" come here.
    private var pickCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private val picker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val uris = r.data?.let { d ->
            d.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: d.data?.let { listOf(it) }
        }.orEmpty()
        pickCallback?.onReceiveValue(if (r.resultCode == RESULT_OK) uris.toTypedArray() else null)
        pickCallback = null
    }
    private var pendingSave: String? = null
    private val saver = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = pendingSave; pendingSave = null
        if (uri != null && text != null) runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            android.widget.Toast.makeText(this, "Backup saved", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    /** The page's file field: photos (several) or a backup file. */
    fun pickFiles(callback: android.webkit.ValueCallback<Array<Uri>>, params: android.webkit.WebChromeClient.FileChooserParams): Boolean {
        pickCallback?.onReceiveValue(null)
        pickCallback = callback
        val intent = runCatching { params.createIntent() }.getOrNull() ?: Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
        if (params.mode == android.webkit.WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        return runCatching { picker.launch(intent); true }.getOrElse { pickCallback = null; false }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // A share is sent once: not again when the activity is recreated (rotation, dark mode, process restore).
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_SHARE)?.let { shared = it; shareSeq = 1 }
        intent.removeExtra(EXTRA_SHARE)
        loadedGen = gen(this)
        setContent {
            Box(Modifier.fillMaxSize().background(bg).systemBarsPadding().imePadding()) {
                // A new pairing (made by the installer while this was open behind it) starts the page afresh.
                key(reload) {
                    CompanionScreen(shared, shareSeq, bridge, onClose = { finish() }, pick = ::pickFiles,
                        onFound = { TvUpdate.onOpen(this@CompanionActivity, lifecycleScope) })
                }
            }
            AppUpdateDialog()
            TvUpdateDialog()
        }
    }

    private var reload by mutableIntStateOf(0)
    private var loadedGen = 0

    /** Every time the companion comes to the front: a changed pairing reloads; updates for the app and the TV. */
    override fun onResume() {
        super.onResume()
        val g = gen(this)
        if (g != loadedGen) { loadedGen = g; reload++ }
        AppUpdate.onOpen(this, lifecycleScope)
        TvUpdate.onOpen(this, lifecycleScope)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_SHARE)?.let { shared = it; shareSeq++ }
        intent.removeExtra(EXTRA_SHARE)
    }

    /** What the page may ask of the app. Only these; the page itself is Veil's, from the TV. */
    private val bridge = object {
        @JavascriptInterface fun close() = runOnUiThread { finish() }
        /** A tap on the page's buttons: "key" for the remote's keys (a firmer click), else a light tick. */
        @JavascriptInterface fun haptic(kind: String) = Haptics.tap(this@CompanionActivity, kind == "key")
        @JavascriptInterface fun paired(on: Boolean) = setPaired(this@CompanionActivity, on)
        /**
         * The phone's pairing, kept by the app rather than in the page's storage (which belongs to one TV
         * address, so it would be lost when the TV's address changes).
         */
        @JavascriptInterface fun getToken(): String? = prefs(this@CompanionActivity).getString("token", null)
        @JavascriptInterface fun setToken(t: String?) {
            val e = prefs(this@CompanionActivity).edit()
            if (t.isNullOrEmpty()) e.remove("token").remove("tv_id") else e.putString("token", t.take(200))
            e.apply()
        }
        /** Which TV this phone is paired with (its random ID), so the app never latches onto another Veil TV. */
        @JavascriptInterface fun tvId(id: String) {
            if (id.isNotEmpty() && id.length <= 40) prefs(this@CompanionActivity).edit().putString("tv_id", id).apply()
        }
        @JavascriptInterface fun look(color: String) = runOnUiThread {
            runCatching { bg = Color(android.graphics.Color.parseColor(color)) }
        }
        @JavascriptInterface fun installer() = runOnUiThread {
            startActivity(Intent(this@CompanionActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_INSTALLER, true))
        }
        /** "Save a backup": the phone's own save dialog. */
        @JavascriptInterface fun save(name: String, text: String) = runOnUiThread {
            if (text.length > 1_000_000) return@runOnUiThread
            pendingSave = text
            runCatching { saver.launch(name.filter { it.isLetterOrDigit() || it in "-_." }.ifEmpty { "veil-settings.json" }) }
        }
        /** "About this TV & app": this app's version, and "Check app for updates". */
        @JavascriptInterface fun appVersion(): String = BuildConfig.VERSION_NAME
        @JavascriptInterface fun checkAppUpdate() = runOnUiThread { AppUpdate.checkNow(this@CompanionActivity, lifecycleScope) }
        /** "Share the link" (a guest invite): the phone's share menu. */
        @JavascriptInterface fun share(text: String) = runOnUiThread {
            runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.take(1000)), null)) }
        }
    }

    companion object {
        const val EXTRA_SHARE = "share"
        private fun prefs(c: Context) = c.getSharedPreferences("companion", Context.MODE_PRIVATE)
        fun paired(c: Context) = prefs(c).getBoolean("paired", false)
        fun setPaired(c: Context, on: Boolean) { prefs(c).edit().putBoolean("paired", on).apply() }
        /** "Pair with a different TV": forget this phone's TV so the next search takes any Veil TV. */
        fun forgetTv(c: Context) {
            prefs(c).edit().remove("url").remove("tv_id").remove("token").putBoolean("paired", false).putInt("gen", gen(c) + 1).apply()
        }
        fun token(c: Context): String? = prefs(c).getString("token", null)?.takeIf { it.isNotEmpty() }
        fun tvId(c: Context): String? = prefs(c).getString("tv_id", null)
        fun url(c: Context): String? = prefs(c).getString("url", null)
        /** Counts pairings made or dropped outside the page, so an open companion knows to start again. */
        fun gen(c: Context) = prefs(c).getInt("gen", 0)
        /** Paired by the installer over ADB right after installing: the same as pairing on the page with a code. */
        fun rememberTv(c: Context, url: String, tvId: String?, token: String) {
            prefs(c).edit().putString("url", url).putString("token", token).putBoolean("paired", true).putInt("gen", gen(c) + 1)
                .apply { if (tvId != null) putString("tv_id", tvId) else remove("tv_id") }.apply()
        }
        /** Same TV, same pairing: only where it answers is updated. */
        fun rememberUrl(c: Context, url: String) { prefs(c).edit().putString("url", url).apply() }
    }
}

private val Txt = Color(0xFFE8EAED)
private val Muted = Color(0xFF9AA3AF)
private val Lime = Color(0xFFD9FF6B)

/**
 * Where this phone's TV answers: the last address if the same TV is still there, else the TV with the same ID
 * that the Wi-Fi announces. Before pairing (no ID yet) any Veil TV will do. Another Veil TV is never taken for
 * the paired one, so with two TVs the app doesn't switch by itself.
 */
private suspend fun findTv(context: Context): String? = withContext(Dispatchers.IO) {
    val prefs = context.getSharedPreferences("companion", Context.MODE_PRIVATE)
    val mine = prefs.getString("tv_id", null)
    prefs.getString("url", null)?.let { url ->
        val id = companionIdAt(url)
        if (id != null && (mine == null || id == mine || id == COMPANION_LEGACY)) return@withContext url
    }
    val found = withTimeoutOrNull(8_000) {
        Discovery.find(context, "_veil._tcp").first { mine == null || it.id == mine }
    } ?: return@withContext null
    val url = "http://${found.host}:${found.port}/"
    Trace.add("companion found on the network")
    prefs.edit().putString("url", url).apply()
    url
}

internal const val COMPANION_LEGACY = "?"

/** The ID of the Veil TV answering at [url], [COMPANION_LEGACY] for a Veil too old to say, or null when nothing answers. */
internal fun companionIdAt(url: String): String? = runCatching {
    val c = URL(url + "api/id").openConnection() as HttpURLConnection
    c.connectTimeout = 1_500; c.readTimeout = 1_500
    try {
        when (c.responseCode) {
            200 -> org.json.JSONObject(c.inputStream.bufferedReader().readText()).optString("id").ifEmpty { COMPANION_LEGACY }
            401, 404 -> COMPANION_LEGACY
            else -> null
        }
    } finally { c.disconnect() }
}.getOrNull()

/** Whether the TV at [url] still knows [token] (true/false), or null when it doesn't answer. */
internal fun companionKnows(url: String, token: String): Boolean? = runCatching {
    val c = URL(url + "api/hello").openConnection() as HttpURLConnection
    c.connectTimeout = 1_500; c.readTimeout = 3_000
    c.setRequestProperty("Authorization", "Bearer $token")
    try {
        when (c.responseCode) { 200 -> true; 401 -> false; else -> null }
    } finally { c.disconnect() }
}.getOrNull()

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
private fun CompanionScreen(
    shared: String?, shareSeq: Int, bridge: Any, onClose: () -> Unit,
    pick: (android.webkit.ValueCallback<Array<Uri>>, android.webkit.WebChromeClient.FileChooserParams) -> Boolean,
    onFound: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var base by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) { searching = true; base = findTv(context); searching = false }
    var web by remember { mutableStateOf<WebView?>(null) }
    BackHandler { web?.takeIf { it.canGoBack() }?.goBack() ?: onClose() }

    val b = base
    LaunchedEffect(b) { if (b != null) onFound() }
    when {
        searching -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            CircularProgressIndicator(color = Lime)
            Spacer(Modifier.height(16.dp))
            Text("Looking for Veil on this Wi-Fi…", color = Muted, fontSize = 15.sp)
        }
        b == null -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("Couldn't find Veil", color = Txt, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Is this phone on the same Wi-Fi as the TV, and is the TV on? The companion needs an up-to-date Veil on the TV.",
                color = Muted, fontSize = 15.sp, lineHeight = 21.sp,
            )
            Spacer(Modifier.height(20.dp))
            Text("Try again", color = Lime, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { attempt++ }.padding(vertical = 10.dp))
            if (CompanionActivity.paired(context)) Text("Pair with a different TV", color = Lime, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { CompanionActivity.forgetTv(context); attempt++ }.padding(vertical = 10.dp))
            Text("Install, update or remove Veil on a TV", color = Lime, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable {
                    context.startActivity(Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_INSTALLER, true))
                }.padding(vertical = 10.dp))
        }
        else -> {
            val host = remember(b) { Uri.parse(b).authority }
            // A share reloads the page with the link after #share= (the count makes every share a new address).
            val target = remember(b, shared, shareSeq) { if (shared != null) b + "#share=" + Uri.encode(shared) + "&n=" + shareSeq else b }
            LaunchedEffect(target) { web?.let { if (it.url != target) it.loadUrl(target) } }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        addJavascriptInterface(bridge, "VeilApp")
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                if (request.url.authority == host) return false
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                return true
                            }
                            override fun onPageFinished(view: WebView, url: String?) { view.evaluateJavascript(HAPTICS_JS, null) }
                        }
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onShowFileChooser(v: WebView, cb: android.webkit.ValueCallback<Array<Uri>>, p: FileChooserParams) = pick(cb, p)
                            // Settings' sign-in links (TMDB…) open a new window: send its address to the phone's browser.
                            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                                val catcher = WebView(view.context)
                                catcher.webViewClient = object : WebViewClient() {
                                    private fun go(u: Uri): Boolean {
                                        if (u.scheme == "about") return false
                                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                        catcher.destroy(); return true
                                    }
                                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = go(r.url)
                                    override fun onPageStarted(v: WebView, u: String?, favicon: android.graphics.Bitmap?) { if (u != null) go(Uri.parse(u)) }
                                }
                                (resultMsg.obj as WebView.WebViewTransport).webView = catcher
                                resultMsg.sendToTarget()
                                return true
                            }
                        }
                        settings.setSupportMultipleWindows(true)
                        loadUrl(target)
                        web = this
                    }
                },
                onRelease = { it.destroy() },
            )
        }
    }
}

/**
 * Haptics for the page (Veil's, from the TV), added by the app so it works with any Veil version: the page's own
 * vibrate calls (each remote key press, hold-to-repeat included) become a firm click, any other button a light tick.
 * A WebView has no vibration of its own.
 */
private const val HAPTICS_JS = """(function(){
if(window.__veilHaptics||!window.VeilApp||!VeilApp.haptic)return;window.__veilHaptics=1;
navigator.vibrate=function(){try{VeilApp.haptic('key')}catch(e){}return true};
document.addEventListener('pointerdown',function(e){
var t=e.target&&e.target.closest&&e.target.closest('button,.btn,label,a,[role=button],input[type=checkbox],input[type=radio]');
if(!t||t.disabled||t.closest('#pad')||t.id==='k-back'||t.id==='k-home')return;
try{VeilApp.haptic('tap')}catch(e){}},true);})();"""

/** The phone's own haptics; off when the phone's touch feedback is off. */
private object Haptics {
    fun tap(c: Context, firm: Boolean) {
        if (android.provider.Settings.System.getInt(c.contentResolver, android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return
        val v = if (android.os.Build.VERSION.SDK_INT >= 31) c.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            else @Suppress("DEPRECATION") c.getSystemService(android.os.Vibrator::class.java)
        if (v == null || !v.hasVibrator()) return
        runCatching {
            v.vibrate(
                if (android.os.Build.VERSION.SDK_INT >= 29)
                    android.os.VibrationEffect.createPredefined(if (firm) android.os.VibrationEffect.EFFECT_CLICK else android.os.VibrationEffect.EFFECT_TICK)
                else android.os.VibrationEffect.createOneShot(if (firm) 18 else 10, android.os.VibrationEffect.DEFAULT_AMPLITUDE)
            )
        }
    }
}
