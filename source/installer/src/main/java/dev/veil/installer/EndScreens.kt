package dev.veil.installer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private val Bg = Color(0xFF0E1116)
private val Card = Color(0xFF171B22)
private val Line = Color(0xFF2A303A)
private val Text = Color(0xFFE8EAED)
private val Muted = Color(0xFF9AA3AF)
private val Lime = Color(0xFFD9FF6B)
private val Teal = Color(0xFF5EE6C8)
private val Amber = Color(0xFFFFC266)

/** Connect → Install → Set up, so setting Veil up reads as part of installing it. */
@Composable
fun StepBar(screen: Screen) {
    val current = when (screen) {
        Screen.START, Screen.PREPARE, Screen.PAIR, Screen.LEGACY, Screen.CONNECTING -> 0
        Screen.REPORT, Screen.WORK -> 1
        Screen.DONE, Screen.SETUP -> 2
        else -> 3
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        listOf("Connect", "Install", "Set up").forEachIndexed { i, label ->
            if (i > 0) Box(Modifier.weight(1f).padding(horizontal = 8.dp).height(2.dp).background(if (i <= current) Lime else Line))
            val done = i < current
            val active = i == current
            Box(
                Modifier.size(24.dp).clip(CircleShape).background(if (done) Lime else Card)
                    .border(1.5.dp, if (done || active) Lime else Line, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Text(if (done) "✓" else "${i + 1}", color = if (done) Bg else if (active) Lime else Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(6.dp))
            Text(label, color = if (active || done) Text else Muted, fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

/** After installing: Veil is on the TV, and setting it up on this phone is clearly the next step. */
@Composable
fun SetUpNext(ui: Ui, inst: Installer) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(Teal), contentAlignment = Alignment.Center) {
            Text("✓", color = Bg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Text("Veil is installed on ${ui.tv?.title ?: "your TV"}", color = Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card)
            .border(1.5.dp, Lime.copy(alpha = .55f), RoundedCornerShape(20.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("LAST STEP", color = Lime, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
        Text("Set up Veil", color = Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Your TV is showing Veil's setup screen. Finish it here, in about two minutes:", color = Muted, fontSize = 15.sp, lineHeight = 21.sp)
        listOf("Where Continue Watching comes from (Trakt, Simkl, …)", "Ad and tracker blocking for the whole TV", "Your theme, weather and apps").forEach {
            Row { Text("•", color = Lime, fontSize = 15.sp, modifier = Modifier.width(18.dp)); Text(it, color = Text, fontSize = 15.sp, lineHeight = 21.sp) }
        }
        Spacer(Modifier.height(2.dp))
        Button(
            onClick = { inst.openSetup() }, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(28.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Bg),
        ) { Text("Set up Veil  →", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
    }
    // What the installer did, folded away: it matters less than the next step.
    var open by remember { mutableStateOf(false) }
    Text(if (open) "Hide what was done ▴" else "Show what was done ▾", color = Muted, fontSize = 14.sp,
        modifier = Modifier.clickable { open = !open }.padding(vertical = 6.dp))
    if (open) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ui.steps.forEach { s ->
            Row {
                Text(if (s.kind == StepKind.WARN) "!" else if (s.kind == StepKind.INFO) "·" else "✓",
                    color = if (s.kind == StepKind.WARN) Amber else if (s.kind == StepKind.INFO) Muted else Teal, fontSize = 14.sp, modifier = Modifier.width(20.dp))
                Text(s.text, color = Muted, fontSize = 14.sp, lineHeight = 19.sp)
            }
        }
    }
}

/** The end: congratulations, a GitHub star, and what to know now. */
@Composable
fun Finished(ui: Ui, inst: Installer, open: (String) -> Unit) {
    Box {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Congrats!", color = Lime, fontSize = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
            Text("Veil is ready on ${ui.tv?.title ?: "your TV"}. Press Home on the remote to see it.", color = Text, fontSize = 17.sp, lineHeight = 24.sp)
            ui.finished.forEach { Text(it, color = Amber, fontSize = 15.sp, lineHeight = 21.sp) }
            if (ui.setupUrl != null && !ui.setupComplete) Text(
                "Not finished with setup? Veil's setup screen is still on the TV; you can also open it later from the Veil menu > Set up from your phone.",
                color = Muted, fontSize = 14.sp, lineHeight = 20.sp,
            )
            if (ui.companion) Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card)
                    .border(1.5.dp, Lime.copy(alpha = .55f), RoundedCornerShape(20.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val context = androidx.compose.ui.platform.LocalContext.current
                Text("This phone is your remote", color = Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("It's paired with ${ui.tv?.title ?: "your TV"} already: what's playing, Continue Watching, search, typing and more. This app opens to it from now on.",
                    color = Muted, fontSize = 15.sp, lineHeight = 21.sp)
                Button(
                    onClick = { context.startActivity(android.content.Intent(context, CompanionActivity::class.java)) },
                    modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Bg),
                ) { Text("Open the remote", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card)
                    .border(1.dp, Line, RoundedCornerShape(20.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Enjoying Veil?", color = Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("Veil is free and open source. A star on GitHub helps other people find it.", color = Muted, fontSize = 15.sp, lineHeight = 21.sp)
                Button(
                    onClick = { open("https://github.com/trbrnt/Veil") }, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Bg),
                ) { Text("★  Star Veil on GitHub", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Good to know", color = Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                listOf(
                    "Veil updates itself. Hold OK on a card or open the Veil menu for more.",
                    "You can turn off Wireless debugging on the TV now (Developer options).",
                    "To undo everything later: this app > Remove Veil and restore the TV.",
                ).forEach { Row { Text("•", color = Lime, fontSize = 15.sp, modifier = Modifier.width(18.dp)); Text(it, color = Muted, fontSize = 15.sp, lineHeight = 21.sp) } }
            }
            if (ui.reportSent) Text("Thanks: the anonymous install report was sent.", color = Muted, fontSize = 13.sp)
            OutlinedButton(
                onClick = { inst.restart() }, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, Line),
            ) { Text("Install on another TV", color = Text, fontSize = 15.sp) }
        }
        Confetti(Modifier.matchParentSize())
    }
}

/** A short burst of confetti, like the computer installers' finale. Drawn once, on top, no touch handling. */
@Composable
private fun Confetti(modifier: Modifier) {
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { t.animateTo(1f, tween(2600, easing = LinearEasing)) }
    val bits = remember {
        val r = Random(7)
        List(90) {
            val angle = Math.toRadians(-90.0 + r.nextDouble(-70.0, 70.0))
            val speed = r.nextDouble(0.55, 1.25)
            Bit(cos(angle).toFloat() * speed.toFloat(), sin(angle).toFloat() * speed.toFloat(),
                listOf(Lime, Teal, Amber, Color.White, Color(0xFFFF8FB1))[r.nextInt(5)], r.nextFloat() * 360f, r.nextFloat() * 720f - 360f)
        }
    }
    if (t.value >= 1f) return
    Canvas(modifier) {
        val p = t.value
        val origin = Offset(size.width / 2f, size.height * 0.08f)
        bits.forEach { b ->
            val x = origin.x + b.vx * size.width * 0.75f * p
            val y = origin.y + b.vy * size.height * 0.35f * p + size.height * 1.1f * p * p // gravity
            val alpha = (1f - p).coerceIn(0f, 1f)
            rotate(b.spin0 + b.spin * p, Offset(x, y)) {
                drawRect(b.color.copy(alpha = alpha), Offset(x - 5f, y - 3f), Size(10f, 6f))
            }
        }
    }
}

private class Bit(val vx: Float, val vy: Float, val color: Color, val spin0: Float, val spin: Float)
