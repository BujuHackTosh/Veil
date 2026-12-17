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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.veil.launcher.LauncherState
import dev.veil.launcher.Screen
import dev.veil.launcher.companion.CompanionServer
import dev.veil.launcher.companion.Phones
import kotlinx.coroutines.delay

/**
 * Veil menu → Phone companion: a QR code that pairs a phone once (the phone keeps a long-lived token), and
 * the phones paired so far. The pairing code only exists while this screen is open and works for one phone;
 * the QR changes after each pairing.
 */
@Composable
fun CompanionScreen(state: LauncherState) {
    DisposableEffect(Unit) {
        CompanionServer.openPairing()
        onDispose { CompanionServer.closePairing() }
    }
    val code = CompanionServer.pairCode
    var url by remember { mutableStateOf<String?>(null) }
    // The address can appear a moment later (network or server still coming up).
    LaunchedEffect(code) { while (true) { url = code?.let { CompanionServer.pairUrl(it) }; delay(if (url == null) 1_000 else 10_000) } }
    val phones = Phones.list
    val done = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { done.requestFocus() } }

    Box(Modifier.fillMaxSize().background(Veil.Bg).padding(horizontal = 72.dp, vertical = 48.dp)) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("PHONE COMPANION", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, color = Veil.Accent)
                Spacer(Modifier.height(8.dp))
                Text("Pair your phone", fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Scan the code with your phone's camera, on the same Wi-Fi as the TV. You only do this once: " +
                        "after that, the page on your phone talks straight to the TV, never over the internet.",
                    fontSize = 13.sp, lineHeight = 19.sp, color = Veil.Text.copy(alpha = 0.7f), modifier = Modifier.width(470.dp),
                )
                Spacer(Modifier.height(26.dp))
                if (CompanionServer.pairLocked) Column(Modifier.width(486.dp).clip(RoundedCornerShape(12.dp)).background(Veil.Glass).padding(18.dp)) {
                    Text("Pairing paused", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Too many wrong codes were tried, so the TV stopped accepting them. If that wasn't you, something " +
                            "on your Wi-Fi may be guessing. Press Try again for a new code.",
                        fontSize = 12.sp, lineHeight = 18.sp, color = Veil.Text.copy(alpha = 0.7f),
                    )
                    Spacer(Modifier.height(12.dp))
                    Pill(onClick = { CompanionServer.openPairing() }, padding = PaddingValues(horizontal = 18.dp, vertical = 7.dp)) {
                        Text("Try again", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    val u = url
                    if (u != null) QrCode(u, Modifier.size(190.dp))
                    else Box(Modifier.size(190.dp).clip(RoundedCornerShape(12.dp)).background(Veil.Glass), contentAlignment = Alignment.Center) {
                        Text("Waiting for\nthe network…", fontSize = 11.sp, color = Veil.Text.copy(alpha = 0.6f))
                    }
                    Spacer(Modifier.width(26.dp))
                    Column(Modifier.width(270.dp)) {
                        Text("Or enter this code", fontSize = 11.sp, color = Veil.Text.copy(alpha = 0.6f))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            CompanionServer.pairPin?.let { it.take(3) + " " + it.drop(3) } ?: "…",
                            fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "in the Veil app on your phone, or at " +
                                (url?.substringBefore('#')?.removePrefix("http://")?.trimEnd('/') ?: "…") + " in a browser.",
                            fontSize = 11.sp, lineHeight = 16.sp, color = Veil.Text.copy(alpha = 0.6f),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("Each code pairs one phone.", fontSize = 10.sp, color = Veil.Text.copy(alpha = 0.45f))
                    }
                }
                Spacer(Modifier.height(30.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(
                        onClick = { state.screen = Screen.HOME },
                        modifier = Modifier.focusRequester(done),
                        padding = PaddingValues(horizontal = 18.dp, vertical = 7.dp),
                    ) { Text("Done", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    if (phones.isNotEmpty()) Pill(
                        onClick = { Phones.forgetAll(); state.showToast("Phones forgotten: they'll need to scan the code again") },
                        padding = PaddingValues(horizontal = 18.dp, vertical = 7.dp),
                    ) { Text("Forget phones", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
            // Paired phones
            Column(
                Modifier.width(330.dp).clip(RoundedCornerShape(22.dp)).background(Veil.Glass).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("PAIRED PHONES", fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp, color = Veil.Text.copy(alpha = 0.55f))
                if (phones.isEmpty()) Text("None yet", fontSize = 12.sp, color = Veil.Text.copy(alpha = 0.5f))
                phones.take(8).forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(28.dp).clip(CircleShape).background(Veil.Glass), contentAlignment = Alignment.Center) {
                            Icon(VeilIcons.Phone, contentDescription = null, modifier = Modifier.size(14.dp), tint = Veil.Text)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(p.name, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text("Last used ${ago(p.seen)}", fontSize = 10.sp, color = Veil.Text.copy(alpha = 0.6f))
                        }
                    }
                }
                if (phones.size > 8) Text("and ${phones.size - 8} more", fontSize = 10.sp, color = Veil.Text.copy(alpha = 0.5f))
            }
        }
    }
}
