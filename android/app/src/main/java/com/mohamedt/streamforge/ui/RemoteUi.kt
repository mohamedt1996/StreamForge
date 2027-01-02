package com.mohamedt.streamforge.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.mohamedt.streamforge.core.clockText
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.remote.FilmShaker
import com.mohamedt.streamforge.remote.RemotePhone
import com.mohamedt.streamforge.remote.RemotePlace
import com.mohamedt.streamforge.remote.RemotePlaying
import com.mohamedt.streamforge.remote.RemoteState
import com.mohamedt.streamforge.remote.RemoteTrack
import com.mohamedt.streamforge.mediaserver.MediaServers
import com.mohamedt.streamforge.remote.RemoteTv
import com.mohamedt.streamforge.ui.screens.Section
import com.mohamedt.streamforge.ui.screens.Toggle
import kotlinx.coroutines.delay

// MARK: On the TV

/** Goes where the phone says, and tells it which page is open. */
@Composable
fun RemoteFollower(nav: Navigator, tab: Tab, select: (Tab) -> Unit) {
    val top = nav.stack.lastOrNull()
    SideEffect { RemoteTv.tab = tab; RemoteTv.title = top?.pageTitle }
    LaunchedEffect(RemoteTv.place) {
        val p = RemoteTv.place ?: return@LaunchedEffect
        RemoteTv.place = null
        if (p.tab == tab && samePage(p.screen, nav.stack.lastOrNull())) return@LaunchedEffect
        if (p.tab != tab || nav.stack.isNotEmpty()) select(p.tab)
        p.screen?.let { nav.push(it) }
    }
}

private fun samePage(a: Screen?, b: Screen?) = if (a is Screen.Detail && b is Screen.Detail) a.item.id == b.item.id else a == b

private val Screen.pageTitle: String
    get() = when (this) {
        is Screen.Detail -> item.title
        is Screen.Person -> name
        is Screen.Collection -> name
        is Screen.Catalog -> entry.title
        is Screen.Category -> title
        Screen.Guide -> tr("TV Guide")
        Screen.Recordings -> tr("Recordings")
        Screen.Radio -> tr("Radio")
        Screen.Calendar -> tr("Release calendar")
        Screen.Dashboard -> tr("Dashboard")
        Screen.Pick -> tr("Pick something for me")
        is Screen.MediaServer -> MediaServers.accounts.firstOrNull { it.id == accountId }?.name ?: "Jellyfin"
    }

/** A phone wants to control this TV. */
@Composable
fun RemoteRequest() {
    val r = RemoteTv.request ?: return
    val first = remember { FocusRequester() }
    SfDialog(tr("Use this phone as a remote?"), { r.deny() }, subtitle = r.name, actions = {
        SfButton("Allow", { r.allow() }, kind = ButtonKind.PRIMARY)
        SfButton("Don't allow", { r.deny() }, focusRequester = first)
    }) {
        Text(tr("Allow it only if the phone shows the same number:"), color = Palette.secondary, fontSize = 18.sp)
        Text(r.code.spaced, style = display(56.sp), modifier = Modifier.padding(vertical = 18.dp))
        Text(tr("It can then open pages, search and play on this TV. You can remove it in Settings."), color = Palette.secondary, fontSize = 16.sp)
        // Not on Allow: a stray press must not let a stranger in.
        InitialFocus(first, always = true)
    }
}

private val String.spaced get() = if (length == 6) take(3) + " " + drop(3) else this

// MARK: On the phone

/** Sends the TV to the page this phone shows. */
@Composable
fun RemoteLeader(nav: Navigator, tab: Tab) {
    val top = nav.stack.lastOrNull()
    val query = if (tab == Tab.SEARCH && top == null) RemotePhone.query else null
    val idle = RemotePhone.state.player == null
    LaunchedEffect(tab, top, query, idle, RemotePhone.active, RemotePhone.follow) {
        // The phone's own downloads and settings are its own business.
        if (!RemotePhone.active || !RemotePhone.follow || !idle || top == Screen.Pick || (top == null && (tab == Tab.SETTINGS || tab == Tab.ACTIVITY))) return@LaunchedEffect
        delay(if (query != null) 600 else 250)
        RemotePhone.show(RemotePlace(tab, top, query))
    }
    LaunchedEffect(RemotePhone.goTo) {
        RemotePhone.goTo?.let { if (!samePage(it, nav.stack.lastOrNull())) nav.push(it) }
        RemotePhone.goTo = null
    }
    val context = LocalContext.current
    LaunchedEffect(RemotePhone.note) {
        RemotePhone.note?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        RemotePhone.note = null
    }
}

/** Seconds, counted on between two messages of the TV. */
@Composable
private fun position(p: RemotePlaying, at: Long): Double {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val running = !p.paused && !p.buffering
    LaunchedEffect(running) { while (running) { now = System.currentTimeMillis(); delay(500) } }
    val more = if (running) ((now - at) / 1000.0).coerceIn(0.0, 3.0) else 0.0
    return (p.position + more).coerceAtMost(maxOf(p.duration, p.position))
}

/** The TV this phone controls, above the tab bar. */
@Composable
fun RemoteBar() {
    val tv = RemotePhone.connected ?: return
    val p = RemotePhone.state.player
    Column(Modifier.fillMaxWidth().background(Palette.raised)) {
        if (p != null && !p.live && p.duration > 0) ProgressLine((position(p, RemotePhone.stateAt) / p.duration).toFloat())
        Row(Modifier.fillMaxWidth().card({ RemotePhone.open = true }, shape = RoundedCornerShape(0.dp)).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Tv, null, tint = Palette.accent, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 9.dp)) {
                Text(p?.title ?: tv, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (p != null) tr("Playing on %s", tv) else tr("What you pick here plays on the TV"), fontSize = 12.sp, color = Palette.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (p != null) RoundKey(if (p.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (p.paused) "Play" else "Pause", 44.dp, plain = true) { RemotePhone.act("toggle") }
            else Text(tr("Remote"), color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 10.dp))
        }
    }
}

/** The remote, over the whole screen. */
@Composable
fun RemoteSheet() {
    if (!RemotePhone.open) return
    Dialog({ RemotePhone.open = false }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DisposableEffect(Unit) {
            RemotePhone.look(true)
            onDispose { RemotePhone.look(false) }
        }
        val tv = RemotePhone.connected
        RemotePage(tv ?: tr("TV remote"), { RemotePhone.open = false }) {
            val pairing = RemotePhone.pairing
            when {
                tv != null -> RemoteControls(RemotePhone.state, position = RemotePhone.state.player?.let { position(it, RemotePhone.stateAt) } ?: 0.0)
                pairing != null -> PairingSteps(pairing)
                else -> TvList(RemotePhone.tvs, RemotePhone.connecting, RemotePhone.error, RemotePhone::isPaired, { RemotePhone.connect(it) }, RemotePhone.typed) { RemotePhone.connect(it) }
            }
        }
    }
}

@Composable
internal fun RemotePage(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    // A dialog's touches don't reach the activity.
    val noticed = Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); FilmShaker.touched() } } }
    Box(noticed.fillMaxSize().background(Palette.background).statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton(Icons.Filled.KeyboardArrowDown, "Close", onClose)
                Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), style = display(18.sp), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.size(48.dp))
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, content = content)
        }
    }
}

@Composable
internal fun ColumnScope.TvList(tvs: List<RemotePhone.Tv>, connecting: String?, error: String?, paired: (RemotePhone.Tv) -> Boolean, onPick: (RemotePhone.Tv) -> Unit,
    typed: String = "", onAddress: (String) -> Unit = {}) {
    Box(Modifier.padding(top = 20.dp, bottom = 18.dp).size(84.dp).clip(CircleShape).background(Palette.surface).hairline(CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Tv, null, tint = Palette.accent, modifier = Modifier.size(40.dp))
    }
    Text(tr("Control your TV from here"), style = display(22.sp), textAlign = TextAlign.Center)
    Text(tr("Search and pick anything on this phone and it plays on the TV."), color = Palette.secondary, fontSize = 15.sp, textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 8.dp, bottom = 22.dp))
    error?.let { Text(it, color = Palette.gold, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 14.dp)) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.surface).hairline(RoundedCornerShape(18.dp)).padding(8.dp)) {
        tvs.forEach { tv ->
            SfListRow(tv.name, { onPick(tv) }, detail = tr(if (tv.name == connecting) "Connecting…" else if (paired(tv)) "Ready" else "Tap to pair"))
        }
        if (tvs.isEmpty()) Text(tr("Looking for TVs…"), color = Palette.secondary, fontSize = 15.sp, modifier = Modifier.padding(12.dp))
    }
    Text(tr("Open StreamForge on the TV. Both need to be on the same Wi-Fi."), color = Palette.tertiary, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
    var typing by remember { mutableStateOf(false) }
    if (!typing) SfButton("Enter the TV's address", { typing = true }, Modifier.padding(top = 18.dp))
    else {
        var address by remember { mutableStateOf(typed) }
        SfTextField(address, { address = it }, "192.168.1.20", Modifier.padding(top = 18.dp), onSubmit = { onAddress(address) })
        Text(tr("On the TV, Settings > Phone as TV remote shows it."), color = Palette.tertiary, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 10.dp))
        SfButton("Connect", { onAddress(address) }, kind = ButtonKind.PRIMARY)
    }
}

@Composable
internal fun ColumnScope.PairingSteps(p: RemotePhone.Pairing, onConfirm: () -> Unit = RemotePhone::confirmPairing) {
    Text(tr("Does the TV show this number?"), style = display(22.sp), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 40.dp))
    Text(p.code.spaced, style = display(52.sp), modifier = Modifier.padding(vertical = 26.dp))
    if (p.confirmed) Text(tr("Now choose Allow on %s", p.tv.name), color = Palette.secondary, fontSize = 16.sp, textAlign = TextAlign.Center)
    else SfButton("Yes, it's the same", onConfirm, kind = ButtonKind.PRIMARY)
}

private const val FEEL_HELP = "This phone shakes with the explosions and engines of a film on the TV. Keep StreamForge open on it: the screen stays on, but dark. It uses some battery."

/** How much this phone shakes with the film on the TV. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmShakePicker() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilmShaker.Strength.entries.forEach { s -> Chip(s.title, FilmShaker.strength == s) { FilmShaker.choose(s) } }
    }
}

/** Black over the whole screen while the phone only shakes: on most phones that costs next to no power. Any touch brings the app back. */
@Composable
fun FilmCurtain() {
    val view = LocalView.current
    DisposableEffect(FilmShaker.awake) {
        view.keepScreenOn = FilmShaker.awake
        onDispose { view.keepScreenOn = false }
    }
    if (!FilmShaker.dark) return
    Dialog({ FilmShaker.touched() }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var minute by remember { mutableIntStateOf(0) }
        // Moves a little every minute, so it doesn't stay in the same pixels for a whole film.
        LaunchedEffect(Unit) { while (true) { delay(60_000); minute++ } }
        Box(Modifier.fillMaxSize().background(Color.Black).card({ FilmShaker.touched() }, shape = RoundedCornerShape(0.dp), border = false), contentAlignment = Alignment.BottomCenter) {
            Text(tr("Tap to show the remote"), color = Color.White.copy(alpha = 0.28f), fontSize = 13.sp,
                modifier = Modifier.padding(start = (minute % 7 * 12).dp, bottom = (40 + minute % 5 * 14).dp))
        }
    }
}

/** A key of the remote. */
@Composable
private fun RoundKey(icon: ImageVector, label: String, size: Dp, plain: Boolean = false, fill: Color = Palette.surface, tint: Color = Color.White, onClick: () -> Unit) {
    val touch = LocalHapticFeedback.current
    Box(Modifier.size(size).clip(CircleShape).then(if (plain) Modifier else Modifier.background(fill).hairline(CircleShape))
        .card({ touch.performHapticFeedback(HapticFeedbackType.LongPress); onClick() }, shape = CircleShape, border = false), contentAlignment = Alignment.Center) {
        Icon(icon, tr(label), tint = tint, modifier = Modifier.size(size * if (plain) 0.6f else 0.48f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.RemoteControls(state: RemoteState, position: Double, act: (String, Double?) -> Unit = RemotePhone::act) {
    var picking by remember { mutableStateOf<String?>(null) }
    state.player?.let { p ->
        NowOnTv(p, position, act, onTracks = { picking = it })
        picking?.let { kind -> TrackDialog(kind, if (kind == "audio") p.audio else p.subtitles, { picking = null }) { id -> act(kind, id.toDouble()); picking = null } }
        Spacer(Modifier.height(22.dp))
    }
    if (state.arrows) {
        Pad(act)
        Spacer(Modifier.height(18.dp))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        RoundKey(Icons.AutoMirrored.Filled.ArrowBack, "Back", 58.dp) { act("back", null) }
        RoundKey(Icons.Filled.Home, "Home", 58.dp) { act("home", null) }
        RoundKey(Icons.AutoMirrored.Filled.VolumeDown, "Volume down", 58.dp) { act("volumeBy", -5.0) }
        RoundKey(Icons.AutoMirrored.Filled.VolumeUp, "Volume up", 58.dp) { act("volumeBy", 5.0) }
    }
    if (!state.arrows) Text(tr("Apple TV moves its selection only with its own remote. Pick on this phone instead: the TV opens it."), color = Palette.tertiary, fontSize = 13.sp,
        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
    Text(tr("Open on the TV"), color = Palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.Start).padding(top = 24.dp, bottom = 10.dp))
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Tab.entries.forEach { t -> Chip(t.title, state.player == null && state.title == null && state.tab == t) { RemotePhone.show(RemotePlace(t), front = true) } }
        Chip("TV Guide", state.title == tr("TV Guide")) { RemotePhone.show(RemotePlace(Tab.LIVE, Screen.Guide), front = true) }
    }
    Spacer(Modifier.height(18.dp))
    if (state.shake && FilmShaker.possible) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.surface).hairline(RoundedCornerShape(16.dp)).padding(14.dp)) {
            Text(tr("Feel the film"), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 10.dp))
            FilmShakePicker()
            Text(tr(FEEL_HELP), color = Palette.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.surface).hairline(RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 4.dp)) {
        Toggle("The TV shows the page I open here", RemotePhone.follow) { RemotePhone.changeFollow(it) }
    }
    Spacer(Modifier.height(14.dp))
    SfButton("Disconnect", { RemotePhone.disconnect() })
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun NowOnTv(p: RemotePlaying, position: Double, act: (String, Double?) -> Unit, onTracks: (String) -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Palette.surface).hairline(RoundedCornerShape(22.dp)).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            p.poster?.let {
                AsyncImage(it, null, Modifier.size(if (p.live) 72.dp else 58.dp, if (p.live) 48.dp else 87.dp).clip(RoundedCornerShape(10.dp)).background(Palette.surfaceHigh),
                    contentScale = if (p.live) ContentScale.Fit else ContentScale.Crop)
                Spacer(Modifier.size(14.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(p.title, style = display(19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                p.subtitle?.let { Text(it, color = Palette.secondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
                if (p.buffering) Text(tr("Loading…"), color = Palette.accent, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (!p.live && p.duration > 0) LeftToRight {
            val at = dragging ?: position.toFloat()
            Column {
                Slider(at.coerceIn(0f, p.duration.toFloat()), { dragging = it }, onValueChangeFinished = { dragging?.let { act("seek", it.toDouble()) }; dragging = null },
                    valueRange = 0f..p.duration.toFloat(), modifier = Modifier.padding(top = 6.dp),
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Palette.accent, inactiveTrackColor = Color.White.copy(alpha = 0.16f)))
                Row(Modifier.fillMaxWidth()) {
                    Text((at * 1000).toLong().clockText(), color = Palette.secondary, fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    Text("-" + ((p.duration - at) * 1000).toLong().coerceAtLeast(0).clockText(), color = Palette.secondary, fontSize = 12.sp)
                }
            }
        }
        LeftToRight {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                RoundKey(Icons.Filled.SkipPrevious, if (p.live) "Previous channel" else "From the start", 46.dp, plain = true) { act("previous", null) }
                RoundKey(Icons.Filled.Replay10, "Back 10 seconds", 46.dp, plain = true) { act("seekBy", -10.0) }
                RoundKey(if (p.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (p.paused) "Play" else "Pause", 66.dp, fill = Color.White, tint = Palette.onFocus) { act("toggle", null) }
                RoundKey(Icons.Filled.Forward30, "Forward 30 seconds", 46.dp, plain = true) { act("seekBy", 30.0) }
                RoundKey(Icons.Filled.SkipNext, if (p.live) "Next channel" else "Next episode", 46.dp, plain = true, tint = if (p.next) Color.White else Palette.tertiary) { if (p.next) act("next", null) }
            }
        }
        p.skip?.let { SfButton(it, { act("skip", null) }, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp), kind = ButtonKind.PRIMARY) }
        Row(Modifier.fillMaxWidth()) {
            val cell = Modifier.weight(1f)
            if (p.audio.size > 1) LabelledAction(Icons.Filled.Audiotrack, "Audio", { onTracks("audio") }, cell)
            if (p.subtitles.isNotEmpty()) LabelledAction(Icons.Filled.ClosedCaption, "Subtitles", { onTracks("subtitle") }, cell)
            p.item?.let { item -> LabelledAction(Icons.Filled.Layers, "Sources", { RemotePhone.goTo = Screen.Detail(item); RemotePhone.open = false }, cell) }
            LabelledAction(Icons.Filled.Stop, "Stop", { act("stop", null) }, cell)
        }
    }
}

@Composable
private fun TrackDialog(kind: String, tracks: List<RemoteTrack>, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    SfDialog(tr(if (kind == "audio") "Audio" else "Subtitles"), onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (kind != "audio") SfListRow(tr("Off"), { onPick(-1) }, selected = tracks.none { it.on })
            tracks.forEach { t -> SfListRow(t.name, { onPick(t.id) }, selected = t.on) }
        }
    }
}

/** Arrows around OK. */
@Composable
private fun Pad(act: (String, Double?) -> Unit) = LeftToRight {
    Box(Modifier.size(248.dp).clip(CircleShape).background(Palette.surface).hairline(CircleShape), contentAlignment = Alignment.Center) {
        @Composable
        fun arrow(icon: ImageVector, label: String, key: String, where: Alignment) =
            Box(Modifier.fillMaxSize().padding(4.dp), contentAlignment = where) { RoundKey(icon, label, 76.dp, plain = true) { act(key, null) } }
        arrow(Icons.Filled.KeyboardArrowUp, "Up", "up", Alignment.TopCenter)
        arrow(Icons.Filled.KeyboardArrowDown, "Down", "down", Alignment.BottomCenter)
        arrow(Icons.Filled.KeyboardArrowLeft, "Left", "left", Alignment.CenterStart)
        arrow(Icons.Filled.KeyboardArrowRight, "Right", "right", Alignment.CenterEnd)
        val touch = LocalHapticFeedback.current
        Box(Modifier.size(88.dp).clip(CircleShape).background(Palette.surfaceHigh).hairline(CircleShape)
            .card({ touch.performHapticFeedback(HapticFeedbackType.LongPress); act("ok", null) }, shape = CircleShape, border = false), contentAlignment = Alignment.Center) {
            Text("OK", style = display(20.sp))
        }
    }
}

// MARK: Settings

@Composable
fun RemoteSettings() {
    if (isTv()) {
        Section("Phone as TV remote", "On the phone, open StreamForge and tap the remote on Home. Both need to be on the same Wi-Fi.") {
            Toggle("Let phones control this TV", RemoteTv.enabled) { RemoteTv.enable(it) }
            RemoteTv.address?.let { Text(tr("If the phone doesn't find this TV, enter this address there: %s", it), color = Palette.secondary, fontSize = 16.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) }
            RemoteTv.paired.forEach { (id, name) ->
                SfListRow(name, { RemoteTv.forget(id) }, detail = tr(if (name in RemoteTv.connected) "Connected" else "Paired"), trailing = tr("Remove"))
            }
        }
    } else {
        Section("Phone as TV remote", "Open StreamForge on the TV, then connect. What you pick on this phone plays there.") {
            SfButton(if (RemotePhone.active) "Open the remote" else "Connect to a TV", { RemotePhone.open = true }, kind = ButtonKind.PRIMARY)
            Toggle("The TV shows the page I open here", RemotePhone.follow) { RemotePhone.changeFollow(it) }
            if (FilmShaker.possible) {
                Text(tr("Feel the film"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
                FilmShakePicker()
                Text(tr(FEEL_HELP), color = Palette.secondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            }
            RemotePhone.paired.forEach { (id, name) -> SfListRow(name, { RemotePhone.forget(id) }, detail = tr("Paired"), trailing = tr("Remove")) }
        }
    }
}
