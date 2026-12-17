package dev.veil.installer

import android.content.Intent
import androidx.lifecycle.lifecycleScope
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Veil's colours (the same as the TV app and the computer installers).
private val Bg = Color(0xFF0E1116)
private val Card = Color(0xFF171B22)
private val Line = Color(0xFF2A303A)
private val Text = Color(0xFFE8EAED)
private val Muted = Color(0xFF9AA3AF)
private val Lime = Color(0xFFD9FF6B)
private val Teal = Color(0xFF5EE6C8)
private val Amber = Color(0xFFFFC266)
private val Red = Color(0xFFFF7A7A)

class MainActivity : ComponentActivity() {
    companion object { const val EXTRA_INSTALLER = "installer" }

    /** Sends the log (as text) to any app: email, a chat, Drive. */
    private fun shareLog() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Veil phone app log")
            .putExtra(Intent.EXTRA_TEXT, Trace.text().ifEmpty { "(empty log)" })
        startActivity(Intent.createChooser(send, "Share the log"))
    }

    private lateinit var installer: Installer

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Paired with a TV: the app is the companion first. Installing is in its settings (which open this with "installer").
        if (savedInstanceState == null && !intent.getBooleanExtra(EXTRA_INSTALLER, false) && CompanionActivity.paired(this)) {
            startActivity(Intent(this, CompanionActivity::class.java))
            finish()
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            return
        }
        installer = (application as InstallerApp).installer
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Lime, background = Bg, surface = Card)) {
                val ui by installer.ui.collectAsState()
                // Keep the screen on while talking to the TV: a sleeping phone can pause the app and its
                // Wi-Fi in the middle of an install.
                val view = androidx.compose.ui.platform.LocalView.current
                val busy = ui.screen in setOf(Screen.PAIR, Screen.CONNECTING, Screen.REPORT, Screen.WORK)
                DisposableEffect(busy) { view.keepScreenOn = busy; onDispose { view.keepScreenOn = false } }
                BackHandler(enabled = ui.screen in setOf(Screen.PREPARE, Screen.PAIR, Screen.LEGACY)) { installer.back() }
                val open: (String) -> Unit = { url -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                Box(Modifier.fillMaxSize().background(Bg).systemBarsPadding().imePadding()) {
                    val setup = ui.setupUrl
                    if (ui.screen == Screen.SETUP && setup != null)
                        SetupPage(setup, onBack = installer::leaveSetup, onDone = { installer.finishSetup() }, openOutside = open)
                    else App(ui, installer, shareLog = ::shareLog, open = open)
                }
                AppUpdateDialog()
            }
        }
    }

    /** Every time the app comes to the front: is there a newer phone app? */
    override fun onResume() {
        super.onResume()
        AppUpdate.onOpen(this, lifecycleScope)
    }
}

@Composable
private fun App(ui: Ui, inst: Installer, shareLog: () -> Unit, open: (String) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp)) {
        Logo()
        Spacer(Modifier.height(22.dp))
        if (ui.mode == Mode.INSTALL && ui.screen != Screen.START && ui.screen != Screen.FAILED) { StepBar(ui.screen); Spacer(Modifier.height(22.dp)) }
        else Spacer(Modifier.height(6.dp))
        AnimatedContent(ui.screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { screen ->
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                when (screen) {
                    Screen.START -> Start(inst)
                    Screen.PREPARE -> Prepare(ui, inst)
                    Screen.PAIR -> Pair(ui, inst)
                    Screen.LEGACY -> Legacy(ui, inst)
                    Screen.CONNECTING -> Working(ui)
                    Screen.REPORT -> Report(ui, inst)
                    Screen.WORK -> Working(ui, inst)
                    Screen.DONE -> if (ui.mode == Mode.INSTALL) SetUpNext(ui, inst) else Done(ui, inst)
                    Screen.FINISHED -> Finished(ui, inst, open)
                    Screen.FAILED -> Failed(ui, inst)
                    Screen.SETUP -> {}
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        Secondary("Share log", shareLog)
        Text("Veil phone app ${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Logo() {
    Column {
        Text(buildAnnotatedString {
            append("veil"); withStyle(SpanStyle(color = Lime)) { append(".") }
        }, color = Text, fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
        Text("A calmer, private home screen for Android TV", color = Muted, fontSize = 14.sp)
        Spacer(Modifier.height(14.dp))
        Box(Modifier.width(160.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Brush.horizontalGradient(listOf(Lime, Teal))))
    }
}

@Composable
private fun Section(title: String) = Text(title, color = Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Info(text: String, color: Color = Muted) = Text(text, color = color, fontSize = 15.sp, lineHeight = 21.sp)

@Composable
private fun Primary(text: String, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp),
    colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Bg, disabledContainerColor = Line, disabledContentColor = Muted),
) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }

@Composable
private fun Secondary(text: String, onClick: () -> Unit) = OutlinedButton(
    onClick, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(24.dp),
    border = BorderStroke(1.dp, Line), colors = ButtonDefaults.outlinedButtonColors(contentColor = Text),
) { Text(text, fontSize = 15.sp) }

@Composable
private fun TextLink(text: String, onClick: () -> Unit) =
    Text(text, color = Lime, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onClick).padding(vertical = 6.dp))

/** A choice list like the computer installers' menus: the first option is picked, tap another to change. */
@Composable
private fun Choice(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).border(1.dp, Line, RoundedCornerShape(16.dp))) {
        options.forEachIndexed { i, o ->
            Row(Modifier.fillMaxWidth().clickable { onSelect(i) }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(18.dp).clip(CircleShape).border(2.dp, if (i == selected) Lime else Muted, CircleShape), contentAlignment = Alignment.Center) {
                    if (i == selected) Box(Modifier.size(9.dp).clip(CircleShape).background(Lime))
                }
                Spacer(Modifier.width(14.dp))
                Text(o, color = if (i == selected) Text else Muted, fontSize = 16.sp, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun Steps(lines: List<String>) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    lines.forEachIndexed { i, l ->
        Row {
            Box(Modifier.size(26.dp).clip(CircleShape).background(Card).border(1.dp, Line, CircleShape), contentAlignment = Alignment.Center) {
                Text("${i + 1}", color = Lime, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Text(l, color = Text, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun Busy(text: String, progress: Float?) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Lime, strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, color = Text, fontSize = 15.sp)
    }
    if (progress != null) LinearProgressIndicator(
        progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
        color = Lime, trackColor = Line,
    )
}

@Composable
private fun Log(steps: List<Step>) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    steps.forEach { s ->
        Row {
            val (glyph, color) = when (s.kind) { StepKind.DONE -> "✓" to Teal; StepKind.INFO -> "·" to Muted; StepKind.WARN -> "!" to Amber }
            Text(glyph, color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
            Text(s.text, color = if (s.kind == StepKind.DONE) Text else Muted, fontSize = 15.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun TvCard(tv: TvInfo) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(16.dp),
) {
    Text(tv.title, color = Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    val sub = listOf(tv.subtitle, "Android ${tv.android}", tv.size).filter { it.isNotBlank() }.joinToString(" · ")
    Text(sub, color = Muted, fontSize = 14.sp)
}

@Composable
private fun Note(ui: Ui) { ui.note?.let { Info(it, Amber) } }

// ---- Screens ----

@Composable
private fun Start(inst: Installer) {
    var pick by remember { mutableIntStateOf(0) }
    Section("What would you like to do?")
    Choice(listOf("Install or update Veil", "Remove Veil and restore the TV"), pick) { pick = it }
    Primary("Continue") { inst.start(if (pick == 0) Mode.INSTALL else Mode.REMOVE) }
    Spacer(Modifier.height(6.dp))
    Info("Your phone and the TV need to be on the same Wi-Fi. Nothing is installed on this phone; everything goes to the TV.")
    Spacer(Modifier.height(18.dp))
    Section("Already have Veil?")
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Secondary("Phone companion") { ctx.startActivity(Intent(ctx, CompanionActivity::class.java)) }
    Info("Control what's playing, Continue Watching, search, typing and your photos. Links shared from IMDb, TMDB, Trakt or Letterboxd (Share → Share to TV) open on the TV.")
}

@Composable
private fun Prepare(ui: Ui, inst: Installer) {
    Section("Get the TV ready")
    Steps(listOf(
        "On the TV, open Settings > Developer options (often under System or Device Preferences). Not there? Settings > System > About, then click 'Build' 7 times.",
        "Developer options > Wireless debugging > On.",
        "Choose 'Pair device with pairing code'. Leave that screen open.",
    ))
    Primary("The TV shows a pairing code") { inst.findTv() }
    TextLink("My TV has USB, Network or ADB debugging instead") { inst.legacy() }
    if (ui.mode == Mode.REMOVE) Info("Paired with this TV before? It still needs Wireless debugging on, but no new code.")
}

@Composable
private fun Pair(ui: Ui, inst: Installer) {
    Section("Pair with the TV")
    val tv = ui.pairWith
    if (tv == null) {
        ui.busy?.let { Busy(it, null) }
        Note(ui)
        if (ui.busy == null) {
            var addr by remember { mutableStateOf("") }
            Field(addr, { addr = it }, "IP address and port, like 192.168.x.x:37123", KeyboardType.Uri)
            Primary("Use this address", addr.isNotBlank()) { inst.manualAddress(addr) }
            Secondary("Search again") { inst.findTv() }
        }
    } else {
        Info("Found the TV at ${tv.address}. Type the 6-digit code it shows:", Text)
        var code by remember { mutableStateOf("") }
        CodeBoxes(code) { code = it.filter(Char::isDigit).take(6) }
        Note(ui)
        if (ui.busy != null) Busy(ui.busy, null)
        else Primary("Pair", code.length == 6) { inst.pair(code) }
    }
}

@Composable
private fun Legacy(ui: Ui, inst: Installer) {
    Section("Connect to the TV")
    Info("Turn on USB debugging (or Network / ADB debugging). The TV's IP address is under Settings > Network.")
    var ip by remember { mutableStateOf("") }
    Field(ip, { ip = it }, "The TV's IP address, like 192.168.x.x", KeyboardType.Uri)
    Note(ui)
    Primary("Connect", ip.isNotBlank()) { inst.connectLegacy(ip) }
    Info("The TV then asks 'Allow debugging?': tick 'Always allow' and choose Allow.")
}

@Composable
private fun Working(ui: Ui, inst: Installer? = null) {
    Section(if (ui.mode == Mode.REMOVE) "Removing Veil" else "Installing Veil")
    ui.tv?.let { TvCard(it) }
    Log(ui.steps)
    ui.busy?.let { Busy(it, ui.progress) }
    val q = ui.question
    if (q != null && inst != null) {
        var pick by remember(q) { mutableIntStateOf(if (q.defaultYes) 0 else 1) }
        Spacer(Modifier.height(4.dp))
        Text(q.text, color = Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Choice(listOf(q.yes, q.no), pick) { pick = it }
        Primary("Continue") { inst.answer(pick == 0) }
    }
}

@Composable
private fun Report(ui: Ui, inst: Installer) {
    val tv = ui.tv ?: return
    Log(ui.steps)
    TvCard(tv)
    ui.known?.let { (name, count) ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Teal.copy(alpha = .12f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Teal))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Works on your $name", color = Teal, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("Veil is installed and running on $count TVs like yours.", color = Muted, fontSize = 14.sp)
            }
        }
    }
    Section("Help others with the same TV?")
    Info("After installing, this app can send one anonymous report: the TV model (${tv.name}), its Android version, the Veil version, and whether it worked (or which step failed).")
    Info("Never sent: your name, IP address, location, the TV's serial or Android ID, your apps, or anything you watch. It's what lets the installer tell others \"Works on your TV\".")
    Info("Details: trbrnt.github.io/Veil/#install-reports")
    var pick by remember { mutableIntStateOf(0) }
    Text("Send an anonymous install report?", color = Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    Choice(listOf("Yes, send the report", "No, don't send anything"), pick) { pick = it }
    Primary("Continue") { inst.reportChoice(pick == 0) }
}

@Composable
private fun Done(ui: Ui, inst: Installer) {
    Section(if (ui.mode == Mode.REMOVE) "Done" else "Veil is ready")
    ui.tv?.let { TvCard(it) }
    Log(ui.steps)
    ui.finished.forEach { Info(it, Text) }
    if (ui.setupUrl != null) Primary("Finish setting up Veil") { inst.openSetup() }
    if (ui.reportSent) Info("Thanks: the anonymous install report was sent.")
    Secondary("Start over") { inst.restart() }
}

@Composable
private fun Failed(ui: Ui, inst: Installer) {
    Section("That didn't work")
    if (ui.steps.isNotEmpty()) Log(ui.steps)
    Info(ui.failure ?: "Something went wrong.", Red)
    if (ui.reportSent) Info("An anonymous report about this was sent, so it can be looked into.")
    Primary("Try again") { inst.restart() }
    Info("Still stuck? Open an issue on github.com/trbrnt/Veil")
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, type: KeyboardType) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), placeholder = { Text(hint, color = Muted) }, singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = type), shape = RoundedCornerShape(14.dp),
    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Lime, unfocusedBorderColor = Line, focusedTextColor = Text, unfocusedTextColor = Text, cursorColor = Lime),
)

/** Six boxes for the pairing code, like the computer installers. */
@Composable
private fun CodeBoxes(code: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    BasicTextField(
        code, onChange, Modifier.focusRequester(focus),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        textStyle = TextStyle(color = Color.Transparent),
        decorationBox = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(6) { i ->
                    val active = i == code.length
                    Box(
                        Modifier.weight(1f).aspectRatio(.82f).clip(RoundedCornerShape(12.dp)).background(Card)
                            .border(if (active) 2.dp else 1.dp, if (active) Lime else Line, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(code.getOrNull(i)?.toString() ?: "", color = Text, fontSize = 26.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center)
                    }
                }
            }
        },
    )
}
