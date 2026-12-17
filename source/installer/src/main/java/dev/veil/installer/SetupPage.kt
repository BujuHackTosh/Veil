package dev.veil.installer

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Veil's phone setup page (served by Veil on the TV), inside this app. Only that page stays here:
 * sign-in pages of other sites (Trakt, Simkl, TMDB, NextDNS…) open in the phone's browser, and the
 * setup page notices on its own when the sign-in is done.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SetupPage(url: String, onBack: () -> Unit, onDone: () -> Unit, openOutside: (String) -> Unit) {
    val host = remember(url) { Uri.parse(url).authority }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    BackHandler { web?.takeIf { it.canGoBack() }?.goBack() ?: onBack() }
    fun ours(u: Uri) = u.authority == host && (u.scheme == "http" || u.scheme == "https")

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Set up Veil", color = Color(0xFFE8EAED), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("Done", color = Color(0xFFD9FF6B), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onDone).padding(8.dp))
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Color(0xFFD9FF6B), trackColor = Color(0xFF2A303A))
        if (failed) Text(
            "Couldn't open the setup page. Is Veil's setup screen still open on the TV, and is this phone on the same Wi-Fi? Tap to try again.",
            color = Color(0xFFFFC266), fontSize = 14.sp,
            modifier = Modifier.fillMaxWidth().clickable { failed = false; web?.loadUrl(url) }.padding(20.dp),
        )
        AndroidView(
            modifier = Modifier.fillMaxSize().background(Color(0xFF0E1116)),
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(0xFF0E1116.toInt())
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.setSupportMultipleWindows(true) // so links that open a new tab reach onCreateWindow
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (ours(request.url)) return false
                            openOutside(request.url.toString()); return true
                        }
                        override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) { loading = true }
                        override fun onPageFinished(view: WebView, u: String?) { loading = false }
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                            if (request.isForMainFrame) { failed = true; loading = false; Trace.add("setup page error: ${error.errorCode} ${error.description}") }
                        }
                    }
                    // "Open Trakt" links and window.open('about:blank') then setting its address: catch the first
                    // real address of the new window and send it to the phone's browser.
                    webChromeClient = object : WebChromeClient() {
                        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                            val catcher = WebView(view.context)
                            catcher.webViewClient = object : WebViewClient() {
                                private fun go(u: Uri): Boolean {
                                    if (u.scheme == "about") return false
                                    openOutside(u.toString()); catcher.destroy(); return true
                                }
                                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = go(r.url)
                                override fun onPageStarted(v: WebView, u: String?, favicon: Bitmap?) { if (u != null) go(Uri.parse(u)) }
                            }
                            (resultMsg.obj as WebView.WebViewTransport).webView = catcher
                            resultMsg.sendToTarget()
                            return true
                        }
                    }
                    Trace.add("setup page: $url")
                    loadUrl(url)
                    web = this
                }
            },
            onRelease = { it.destroy() },
        )
    }
}
