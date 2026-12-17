@file:OptIn(ExperimentalTvMaterial3Api::class)

package dev.veil.launcher.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.veil.launcher.LauncherState
import dev.veil.launcher.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val StoreTileShape = RoundedCornerShape(18.dp)
private val CATEGORIES = listOf(
    "watch" to "WATCH", "listen" to "LISTEN", "play" to "PLAY", "home" to "HOME & PHOTOS", "tools" to "TOOLS",
)

/** The Veil Store: open-source TV apps, installed from their own GitHub releases and kept up to date. */
@Composable
fun StoreScreen(state: LauncherState) {
    val apps = Store.apps
    val changes = Store.changes
    var open by remember { mutableStateOf<Store.App?>(null) }
    val firstFocus = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // What's installed, re-read when an app comes or goes (PackageManager, off the main thread).
    val states by androidx.compose.runtime.produceState(emptyMap<String, Store.State>(), apps, changes) {
        value = withContext(Dispatchers.IO) { apps.associate { it.id to Store.state(it) } }
    }
    LaunchedEffect(apps.isNotEmpty(), states.isNotEmpty()) {
        if (apps.isNotEmpty() && states.isNotEmpty()) { delay(60); runCatching { firstFocus.requestFocus() } }
    }

    Column(Modifier.fillMaxSize().background(Veil.Bg).padding(start = 48.dp, end = 48.dp, top = 26.dp)) {
        TopBar(state, Modifier.zIndex(1f))
        Spacer(Modifier.height(28.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column {
                Text("Store", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp)
                Text(
                    "Open-source apps, straight from their developers' GitHub. Checked, installed and kept up to date by Veil.",
                    fontSize = 10.sp, color = Veil.Text.copy(alpha = 0.6f),
                )
            }
            Spacer(Modifier.weight(1f))
            Pill(
                onClick = { Store.autoUpdates = !Store.autoUpdates },
                padding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    "Automatic updates · " + if (Store.autoUpdates) "On" else "Off",
                    fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        if (apps.isEmpty()) {
            Column(Modifier.padding(top = 40.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    Store.error ?: "Loading the Store…",
                    fontSize = 13.sp, color = Veil.Text.copy(alpha = 0.75f),
                )
                if (Store.error != null && !Store.loading) Pill(
                    onClick = { scope.launch(Dispatchers.IO) { Store.refresh(force = true) } },
                    padding = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                    modifier = Modifier.focusRequester(firstFocus),
                ) { Text("Try again", fontSize = 10.sp, fontWeight = FontWeight.SemiBold) }
            }
            LaunchedEffect(Unit) { delay(60); runCatching { firstFocus.requestFocus() } }
            return@Column
        }

        // Most-starred first in every section (then by name).
        val byStars = apps.sortedWith(compareByDescending<Store.App> { it.stars }.thenBy { it.name.lowercase() })
        val updates = byStars.filter { states[it.id] == Store.State.UPDATE || Store.jobs[it.id] != null }
        val sections = buildList {
            if (updates.isNotEmpty()) add("UPDATES & DOWNLOADS" to updates)
            CATEGORIES.forEach { (cat, title) ->
                byStars.filter { it.category == cat && it !in updates }.takeIf { it.isNotEmpty() }?.let { add(title to it) }
            }
        }
        val first = sections.firstOrNull()?.second?.firstOrNull()
        LazyVerticalGrid(
            columns = GridCells.Fixed(5),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 40.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            sections.forEach { (title, list) ->
                item(key = "h-$title", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        title, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp,
                        color = Veil.Text.copy(alpha = 0.55f), modifier = Modifier.padding(top = 10.dp),
                    )
                }
                items(list, key = { "${title}-${it.id}" }) { app ->
                    StoreTile(
                        app = app,
                        state = states[app.id],
                        job = Store.jobs[app.id],
                        onClick = { Store.clearFailed(app); open = app },
                        modifier = if (app == first) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
        }
    }
    open?.let { app -> StoreAppDialog(state, app) { open = null } }
}

@Composable
private fun StoreTile(app: Store.App, state: Store.State?, job: Store.Job?, onClick: () -> Unit, modifier: Modifier) {
    val glass = rememberGlassMotion()
    Column(modifier) {
        Card(
            onClick = { Sfx.select(); onClick() },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).focusSound().glassTilt(glass),
            shape = CardDefaults.shape(StoreTileShape),
            scale = CardDefaults.scale(focusedScale = 1.05f),
            border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.5.dp, Veil.Text), shape = StoreTileShape)),
            colors = CardDefaults.colors(containerColor = Color(0xFF22252C), focusedContainerColor = Color(0xFF2C3038)),
        ) {
            Box(Modifier.fillMaxSize().glassGlint(glass)) {
                Banner(app, Modifier.fillMaxSize())
                if (app.stars > 0) Row(
                    Modifier.align(Alignment.TopStart).padding(7.dp).clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.62f)).padding(start = 6.dp, end = 7.dp, top = 3.dp, bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(VeilIcons.StarFilled, contentDescription = null, modifier = Modifier.size(9.dp), tint = Color(0xFFFFD166))
                    Spacer(Modifier.width(3.dp))
                    Text(starCount(app.stars), fontSize = 8.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                when {
                    job != null && !job.failed -> Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f)),
                    ) {
                        Box(
                            Modifier.fillMaxHeight().fillMaxWidth(if (job.progress >= 0f) job.progress.coerceIn(0.03f, 1f) else 1f)
                                .background(Veil.Accent.copy(alpha = if (job.progress >= 0f) 1f else 0.5f)),
                        )
                    }
                    state == Store.State.OPEN -> Badge(Modifier.align(Alignment.TopEnd)) {
                        Icon(VeilIcons.Check, contentDescription = "Installed", modifier = Modifier.size(11.dp), tint = Veil.Ink)
                    }
                    state == Store.State.UPDATE -> Badge(Modifier.align(Alignment.TopEnd)) {
                        Icon(VeilIcons.Download, contentDescription = "Update", modifier = Modifier.size(11.dp), tint = Veil.Ink)
                    }
                    else -> Unit
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(app.name, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            statusLine(app, state, job), fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (job?.failed == true || state == Store.State.UPDATE) Veil.Accent else Veil.Text.copy(alpha = 0.55f),
        )
    }
}

@Composable
private fun Badge(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier.padding(7.dp).size(20.dp).clip(CircleShape).background(Veil.Accent), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Banner(app: Store.App, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Text(app.name, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Veil.Text.copy(alpha = 0.7f))
        if (app.art != null) AsyncImage(
            model = app.art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
    }
}

/** 940, 4.6k, 41k. */
private fun starCount(n: Int): String = when {
    n < 1000 -> "$n"
    n < 10_000 -> "%.1fk".format(java.util.Locale.ROOT, n / 1000.0).replace(".0k", "k")
    else -> "${(n + 500) / 1000}k"
}

private fun size(bytes: Long) = if (bytes >= 1_000_000) "${(bytes + 500_000) / 1_000_000} MB" else "${(bytes + 500) / 1000} kB"

private fun statusLine(app: Store.App, state: Store.State?, job: Store.Job?): String = when {
    job != null && job.progress >= 0f && !job.failed -> "${job.step.removeSuffix("…")} ${(job.progress * 100).toInt()}%"
    job != null -> job.step
    state == Store.State.OPEN -> "Installed"
    state == Store.State.UPDATE -> "Update to ${app.version}"
    state == Store.State.OTHER_BUILD -> "Another version installed"
    state == Store.State.UNSUPPORTED -> "Not available for this TV"
    else -> Store.fileFor(app)?.let { size(it.size) } ?: ""
}

/** One app: what it is, where it comes from, and Install / Update / Open / Remove. */
@Composable
private fun StoreAppDialog(state: LauncherState, app: Store.App, onClose: () -> Unit) {
    val context = LocalContext.current
    val main = remember { FocusRequester() }
    val job = Store.jobs[app.id]
    val st by androidx.compose.runtime.produceState<Store.State?>(null, app, Store.changes, job == null) {
        value = withContext(Dispatchers.IO) { Store.state(app) }
    }
    val installed by androidx.compose.runtime.produceState<Store.Installed?>(null, app, Store.changes, job == null) {
        value = withContext(Dispatchers.IO) { Store.installed(app) }
    }
    val file = remember(app) { Store.fileFor(app) }
    var needsPermission by remember { mutableStateOf(false) }
    val install = {
        if (!Store.canInstall()) {
            needsPermission = true
            if (!dev.veil.launcher.data.SelfUpdate.openPermission(context))
                state.showToast("Allow Veil to install apps in the TV's settings (Security, Unknown sources)")
        } else { needsPermission = false; Store.install(app) }
    }
    Dialog(onDismissRequest = { Sfx.back(); onClose() }) {
        Column(
            Modifier.clearAndSetSemantics { }.width(440.dp).clip(RoundedCornerShape(20.dp)).background(Veil.Sheet)
                .border(1.dp, Veil.Line, RoundedCornerShape(20.dp)),
        ) {
            Banner(app, Modifier.fillMaxWidth().aspectRatio(16f / 6.5f).background(Color(0xFF22252C)))
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    CATEGORIES.firstOrNull { it.first == app.category }?.second ?: "APP",
                    fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, color = Veil.Accent,
                )
                Text(app.name, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp)
                Text(app.summary, fontSize = 12.sp, lineHeight = 17.sp)
                val facts = buildList {
                    add("Version ${app.version}")
                    if (app.stars > 0) add("${starCount(app.stars)} stars on GitHub")
                    file?.let { add(size(it.size)) }
                    released(app.released)?.let { add(it) }
                    add("github.com/${app.repo}")
                }
                Text(facts.joinToString(" · "), fontSize = 9.5.sp, color = Veil.Text.copy(alpha = 0.6f))
                installed?.let { i ->
                    if (st == Store.State.UPDATE || st == Store.State.OPEN) Text(
                        "On this TV: ${i.versionName.ifBlank { "installed" }}" +
                            when {
                                i.ours -> " · updated by Veil"
                                i.store != null -> " · from ${i.store}"
                                else -> ""
                            },
                        fontSize = 9.5.sp, color = Veil.Text.copy(alpha = 0.6f),
                    )
                }
                when {
                    job != null -> Text(
                        if (job.progress >= 0f && !job.failed) "${job.step.removeSuffix("…")} ${(job.progress * 100).toInt()}%" else job.step,
                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Veil.Accent,
                    )
                    needsPermission -> Text(
                        "Allow Veil to install apps on the screen that opened, then press Install again.",
                        fontSize = 11.sp, lineHeight = 16.sp, color = Veil.Accent,
                    )
                    st == Store.State.OTHER_BUILD -> Text(
                        (installed?.store?.let { "${app.name} on this TV comes from $it, which keeps it up to date. " }
                            ?: "A different build of ${app.name} is on this TV. ") +
                            "It's signed differently from the GitHub version, so the Store leaves it alone. To switch, " +
                            "remove it first (its settings are removed with it).",
                        fontSize = 11.sp, lineHeight = 16.sp, color = Veil.Text.copy(alpha = 0.8f),
                    )
                    st == Store.State.UPDATE && installed?.store != null -> Text(
                        "${installed?.store} keeps ${app.name} up to date. A newer version is already on GitHub: " +
                            "update here if you don't want to wait (Android may ask to confirm).",
                        fontSize = 11.sp, lineHeight = 16.sp, color = Veil.Text.copy(alpha = 0.8f),
                    )
                    st == Store.State.UPDATE && android.os.Build.VERSION.SDK_INT < 31 -> Text(
                        "This TV's Android version asks you to confirm every update.",
                        fontSize = 11.sp, lineHeight = 16.sp, color = Veil.Text.copy(alpha = 0.8f),
                    )
                    st == Store.State.UPDATE && installed?.ours != true -> Text(
                        "Android asks you to confirm this once. After that, Veil keeps ${app.name} up to date by itself.",
                        fontSize = 11.sp, lineHeight = 16.sp, color = Veil.Text.copy(alpha = 0.8f),
                    )
                    st == Store.State.UNSUPPORTED -> Text(
                        "There's no version of ${app.name} for this TV's processor or Android version.",
                        fontSize = 11.sp, lineHeight = 16.sp, color = Veil.Text.copy(alpha = 0.8f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                val busy = job != null && !job.failed
                val retry = job?.failed == true
                val buttons: List<Pair<String, () -> Unit>> = when {
                    busy -> listOf("Close" to onClose)
                    st == Store.State.INSTALL -> listOf((if (retry) "Try again" else "Install") to install)
                    st == Store.State.UPDATE -> listOf(
                        (if (retry) "Try again" else "Update") to install,
                        "Open" to { Store.open(context, app); onClose() },
                        "Remove" to { Store.remove(context, app); Unit },
                    )
                    st == Store.State.OPEN -> listOf(
                        "Open" to { Store.open(context, app); onClose() },
                        "Remove" to { Store.remove(context, app); Unit },
                    )
                    st == Store.State.OTHER_BUILD -> listOf(
                        "Remove it" to { Store.remove(context, app); Unit },
                        "Open it" to { Store.open(context, app); onClose() },
                    )
                    else -> listOf("Close" to onClose)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    buttons.forEachIndexed { i, (label, action) ->
                        Pill(
                            onClick = action, padding = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                            modifier = if (i == 0) Modifier.focusRequester(main) else Modifier,
                        ) { Text(label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
                Text("Back to close", fontSize = 8.5.sp, color = Veil.Text.copy(alpha = 0.45f))
            }
        }
    }
    // Focus the main button once it exists (the state is read off the main thread first).
    LaunchedEffect(st != null, job == null) { if (st != null) { delay(120); runCatching { main.requestFocus() } } }
}

private fun released(date: String): String? = runCatching {
    val d = java.time.LocalDate.parse(date)
    "released " + java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy").format(d)
}.getOrNull()
