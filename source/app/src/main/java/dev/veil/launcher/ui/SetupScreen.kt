package dev.veil.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.veil.launcher.LauncherState
import dev.veil.launcher.data.NextDnsStats
import dev.veil.launcher.data.TmdbAccount
import dev.veil.launcher.setup.SetupServer
import kotlinx.coroutines.delay

/**
 * "Set up Veil from your phone": a QR code (and the address) for the setup page the TV serves on the home
 * network, and a live checklist that ticks off as things are chosen on the phone. Shown on a fresh install
 * and from the Veil menu. The page only exists while this screen is open.
 */
@Composable
fun SetupScreen(state: LauncherState) {
    val context = LocalContext.current
    val server = remember { SetupServer(context.applicationContext, state) }
    var url by remember { mutableStateOf<String?>(null) }
    // Keep the TV awake while someone is busy on their phone.
    val view = LocalView.current
    DisposableEffect(Unit) {
        server.start()
        view.keepScreenOn = true
        onDispose { server.stop(); view.keepScreenOn = false }
    }
    // The address can appear a moment later (network still coming up on a fresh boot).
    LaunchedEffect(Unit) { while (true) { url = server.url; delay(if (url == null) 1_000 else 10_000) } }
    // Refresh the checklist now and then (TMDB sign-in and similar change outside Compose state).
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_500); tick++ } }

    Box(Modifier.fillMaxSize().background(Veil.Bg).padding(horizontal = 72.dp, vertical = 48.dp)) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("WELCOME TO VEIL", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, color = Veil.Accent)
                Spacer(Modifier.height(8.dp))
                Text("Set up Veil from your phone", fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Scan the code with your phone's camera. Your phone must be on the same Wi-Fi as the TV. " +
                        "Everything goes straight from your phone to the TV.",
                    fontSize = 13.sp, lineHeight = 19.sp, color = Veil.Text.copy(alpha = 0.7f), modifier = Modifier.width(470.dp),
                )
                Spacer(Modifier.height(26.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val u = url
                    if (u != null) QrCode(u, Modifier.size(190.dp))
                    else Box(Modifier.size(190.dp).clip(RoundedCornerShape(12.dp)).background(Veil.Glass), contentAlignment = Alignment.Center) {
                        Text("Waiting for\nthe network…", fontSize = 11.sp, color = Veil.Text.copy(alpha = 0.6f))
                    }
                    Spacer(Modifier.width(26.dp))
                    Column {
                        Text("Or open this on your phone", fontSize = 11.sp, color = Veil.Text.copy(alpha = 0.6f))
                        Spacer(Modifier.height(4.dp))
                        Text(u?.removePrefix("http://") ?: "…", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(30.dp))
                Pill(onClick = { state.finishSetup() }, padding = PaddingValues(horizontal = 18.dp, vertical = 7.dp)) {
                    Text("Skip for now", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))
                Text("You can open this again from the Veil menu", fontSize = 10.sp, color = Veil.Text.copy(alpha = 0.45f))
            }
            // Live checklist
            @Suppress("UNUSED_EXPRESSION") tick
            Column(
                Modifier.width(330.dp).clip(RoundedCornerShape(22.dp)).background(Veil.Glass).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("ON YOUR PHONE", fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp, color = Veil.Text.copy(alpha = 0.55f))
                Check("Continue Watching", if (state.connected) state.service.title else null)
                Check("TMDB account", TmdbAccount.username ?: if (TmdbAccount.isConnected) "Connected" else null)
                Check("Plays shows with", state.player.title.takeIf { state.isInstalled(state.player) })
                Check("Ad blocking", if (NextDnsStats.enabled) "NextDNS" else if (state.dnsOn) "AdGuard DNS" else null)
                Check("Weather", state.weatherPlace)
                Check("Theme", ThemeState.current.name)
            }
        }
    }
}

@Composable
private fun Check(label: String, value: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(20.dp).clip(CircleShape).background(if (value != null) Veil.Accent else Veil.Glass),
            contentAlignment = Alignment.Center,
        ) {
            if (value != null) Icon(VeilIcons.Check, contentDescription = null, modifier = Modifier.size(12.dp), tint = Veil.Ink)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(value ?: "Not set", fontSize = 10.sp, color = Veil.Text.copy(alpha = if (value != null) 0.7f else 0.4f))
        }
    }
}
