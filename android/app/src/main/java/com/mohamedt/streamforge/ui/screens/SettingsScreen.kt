package com.mohamedt.streamforge.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.isExpandedWidth
import com.mohamedt.streamforge.BuildConfig
import com.mohamedt.streamforge.ui.SfButton
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Tv
import com.mohamedt.streamforge.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.SfTextField
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.core.ControlD
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.byteText
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.core.SettingsValues
import com.mohamedt.streamforge.core.Updates
import com.mohamedt.streamforge.dispatcharr.AuthMode
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.GuideRepo
import com.mohamedt.streamforge.dispatcharr.Server
import com.mohamedt.streamforge.library.LiveRecorder
import com.mohamedt.streamforge.mediaserver.MediaServers
import com.mohamedt.streamforge.mediaserver.Plex
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.player.SourceKind
import com.mohamedt.streamforge.stremio.Addons
import com.mohamedt.streamforge.sync.ManagedRemoval
import com.mohamedt.streamforge.sync.ManagedRemovalDialog
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.sync.WatchParty
import com.mohamedt.streamforge.sync.managedKindLabel
import com.mohamedt.streamforge.sync.SyncDevice
import com.mohamedt.streamforge.torrent.TorrServer
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.library.AutoDownloads
import com.mohamedt.streamforge.library.Downloads
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.ui.LocalNav
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.PinPad
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.isTv
import com.mohamedt.streamforge.ui.updateStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun Section(title: String, footer: String? = null, content: @Composable () -> Unit) {
    val tv = isTv()
    Column(Modifier.fillMaxWidth().widthIn(max = 900.dp).padding(vertical = if (tv) 14.dp else 8.dp)) {
        if (tv) {
            Text(tr(title), style = display(20.sp), modifier = Modifier.padding(bottom = 10.dp))
        } else {
            Text(tr(title), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(if (tv) 18.dp else 14.dp)).background(Palette.surface).padding(if (tv) 20.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (tv) 14.dp else 10.dp)) {
            ProvideTextStyle(TextStyle(fontSize = if (tv) 18.sp else 16.sp)) { content() }
        }
        footer?.let { Text(tr(it), fontSize = if (tv) 15.sp else 12.sp, color = Palette.secondary, modifier = Modifier.padding(top = 8.dp)) }
    }
}

@Composable
internal fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    if (!isTv()) {
        Row(Modifier.fillMaxWidth().card({ onChange(!value) }).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(label), Modifier.weight(1f))
            Switch(checked = value, onCheckedChange = onChange)
        }
        return
    }
    // TV: the whole row is one large focus target; the switch only shows the state.
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .card({ onChange(!value) }, shape = RoundedCornerShape(14.dp), focusScale = 1.02f, border = false, glow = false, onFocus = { focused = it })
            .background(if (focused) Color.White else Palette.surfaceHigh)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr(label), Modifier.weight(1f), fontSize = 18.sp, color = if (focused) Palette.onFocus else Color.White)
        Switch(checked = value, onCheckedChange = null)
    }
}

@Composable
internal fun <T> Choice(label: String, options: List<Pair<T, String>>, value: T, onChange: (T) -> Unit) {
    val tv = isTv()
    Column {
        Text(tr(label))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = if (tv) 10.dp else 6.dp, bottom = if (tv) 4.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(if (tv) 12.dp else 8.dp)) {
            options.forEach { (v, name) -> Chip(name, v == value) { onChange(v) } }
        }
    }
}

@Composable
internal fun Field(label: String, value: String, secret: Boolean = false, onChange: (String) -> Unit) {
    SfTextField(value, onChange, if (isTv()) "Not set" else label, label = label, secret = secret)
}

/** Text-style action: a material text button on phones, a large focusable pill on TV. */
@Composable
internal fun ActionText(onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    if (!isTv()) {
        TextButton(onClick = onClick, enabled = enabled, content = content)
        return
    }
    TvAction(onClick, enabled, primary = false, content = content)
}

/** Filled action: a material button on phones, a gradient pill (white when focused) on TV. */
@Composable
internal fun ActionPrimary(
    onClick: () -> Unit,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    content: @Composable RowScope.() -> Unit,
) {
    if (!isTv()) {
        Button(onClick = onClick, enabled = enabled, colors = colors, content = content)
        return
    }
    TvAction(onClick, enabled, primary = true, content = content)
}

@Composable
private fun TvAction(onClick: () -> Unit, enabled: Boolean, primary: Boolean, content: @Composable RowScope.() -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(percent = 50)
    val clickable = if (enabled) {
        Modifier.card(onClick, shape = shape, focusScale = 1.05f, border = false, glow = primary, onFocus = { focused = it })
    } else {
        Modifier.clip(shape)
    }
    CompositionLocalProvider(LocalContentColor provides if (focused) Palette.onFocus else Color.White) {
        ProvideTextStyle(TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold)) {
            Row(
                Modifier.padding(end = 10.dp).height(50.dp).alpha(if (enabled) 1f else 0.4f).then(clickable)
                    .background(if (focused) SolidColor(Color.White) else if (primary) Palette.gradient else SolidColor(Palette.surfaceHigh))
                    .padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/** On/off control: a switch on phones, a focusable "On"/"Off" pill on TV. */
@Composable
private fun SettingSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    if (!isTv()) {
        Switch(checked = checked, onCheckedChange = onChange)
        return
    }
    TvAction({ onChange(!checked) }, enabled = true, primary = checked) { Text(if (checked) "On" else "Off") }
}

private fun upd(f: (SettingsValues) -> SettingsValues) = Settings.update(f)

@Composable
fun SettingsScreen() {
    val s = Settings.values
    val tv = isTv()
    if (Profiles.settingsLocked) {
        val nav = com.mohamedt.streamforge.ui.LocalNav.current
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            PinPad("Parent PIN", onCancel = { if (Profiles.all.size > 1) Profiles.choosing = true else nav.clear() }) { Profiles.openSettings(it) }
        }
        return
    }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    if (tv || isExpandedWidth()) {
        // Room for both: the groups on the left, the chosen one on the right.
        val group = settingsGroups.firstOrNull { it.title == open } ?: settingsGroups.first()
        Row(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.width(if (tv) 360.dp else 340.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(start = if (tv) Dims.gutter() - 12.dp else 12.dp, end = 12.dp, top = if (tv) Dims.overscanY else 16.dp, bottom = 40.dp)) {
                item { PageTitle("Settings", Modifier.padding(start = 12.dp, bottom = 14.dp)) }
                items(settingsGroups, key = { it.title }) { g -> GroupRow(g, selected = g == group) { open = g.title } }
            }
            // A new list for each group, so it starts at its top.
            key(group.title) {
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(start = 20.dp, end = Dims.gutter(),
                    top = if (tv) Dims.overscanY else 16.dp, bottom = Dims.overscanY + 40.dp)) { group.content(this, s) }
            }
        }
        return
    }
    val group = settingsGroups.firstOrNull { it.title == open }
    BackHandler(enabled = group != null) { open = null }
    key(group?.title) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Dims.gutter(), end = Dims.gutter(), top = 12.dp, bottom = 40.dp)) {
            if (group == null) {
                item { PageTitle("Settings", Modifier.padding(bottom = 14.dp)) }
                item {
                    Column(Modifier.clip(RoundedCornerShape(18.dp)).background(Palette.surface).padding(6.dp)) {
                        settingsGroups.forEach { g -> GroupRow(g, selected = false) { open = g.title } }
                    }
                }
            } else {
                item {
                    Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { open = null }, Modifier.offset(x = (-12).dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back")) }
                        Text(tr(group.title), style = display(24.sp))
                    }
                }
                group.content(this, s)
            }
        }
    }
}

/** A page of settings. [hint] says what is in it. */
private class SettingsGroup(val title: String, val hint: String, val icon: ImageVector, val color: Color, val content: LazyListScope.(SettingsValues) -> Unit)

private val settingsGroups = listOf(
    SettingsGroup("Server and Live TV", "Dispatcharr, channels, guide", Icons.Filled.LiveTv, Color(0xFFE0474C)) { s -> item { DispatcharrSection() }; item { LiveTvSection(s) } },
    SettingsGroup("Jellyfin and Plex", "Films and series from your own servers", Icons.Filled.Dns, Color(0xFF5B8C2A)) { _ -> item { MediaServersSection() } },
    SettingsGroup("Addons", "Stremio catalogs and streams", Icons.Filled.Extension, Color(0xFF8C5CF5)) { _ -> item { AddonsSection() } },
    SettingsGroup("Playback", "Quality, skipping, subtitles", Icons.Filled.PlayArrow, Color(0xFF2F7DF6)) { s -> item { PlayerSection(s) }; item { SubtitleSection(s) } },
    SettingsGroup("Torrents and downloads", "Engine, cache, start times", Icons.Filled.Bolt, Color(0xFFDB8A1E)) { s ->
        item { TorrentSection(s) }
        item { SpeedSection() }
        if (Downloads.supported) item { DownloadSection(s) }
    },
    SettingsGroup("Artwork and Trakt", "TMDB, ratings, Trakt account", Icons.Filled.Image, Color(0xFF1F9D74)) { s -> item { MetadataSection(s) }; item { TraktSection() } },
    SettingsGroup("Import lists", "From Letterboxd, IMDb and Trakt", Icons.AutoMirrored.Filled.PlaylistAdd, Color(0xFFE07A3F)) { _ -> item { com.mohamedt.streamforge.ui.ImportSection() } },
    SettingsGroup("Profiles and layout", "Who's watching, kids, interface", Icons.Filled.People, Color(0xFFD4488E)) { _ ->
        item { ProfilesSection() }
        item { com.mohamedt.streamforge.ui.InterfaceSetting() }
        item { TextSizeSection() }
        item { ArtworkSection() }
    },
    SettingsGroup("Phone as TV remote", "Search and play on the TV from the phone", Icons.Filled.SettingsRemote, Color(0xFF4F6BED)) { _ -> item { com.mohamedt.streamforge.ui.RemoteSettings() } },
    SettingsGroup("Sync", "The same library on every device", Icons.Filled.Sync, Color(0xFF1E9FB4)) { _ ->
        if (ServerSync.isAdmin) item { DashboardSection() }
        item { SyncServerSection() }
        if (ServerSync.signedIn) item { WatchPartySection() }
    },
    SettingsGroup("Control D DNS", "A DNS of your own, for live TV only", Icons.Filled.Language, Color(0xFF3C7A89)) { _ -> item { ControlDSection() } },
    SettingsGroup("Is everything working?", "Checks each part and says what to do", Icons.Filled.MonitorHeart, Color(0xFF2FA36B)) { _ -> item { com.mohamedt.streamforge.ui.SelfCheckSection() } },
    SettingsGroup("About and updates", "Version, new builds", Icons.Filled.Info, Color(0xFF6B7080)) { s -> item { AboutSection(s) } },
)

@Composable
private fun GroupRow(g: SettingsGroup, selected: Boolean, onClick: () -> Unit) {
    val tv = isTv()
    var focused by remember { mutableStateOf(false) }
    val lit = focused && tv
    Row(
        Modifier.fillMaxWidth().card(onClick, shape = RoundedCornerShape(14.dp), focusScale = if (tv) 1.02f else 1f, border = !tv, glow = false,
            focusKey = "settings/${g.title}", onFocus = { focused = it })
            .background(if (lit) Color.White else if (selected) Palette.surfaceHigh else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(g.color), contentAlignment = Alignment.Center) {
            Icon(g.icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(tr(g.title), fontSize = if (tv) 18.sp else 16.sp, fontWeight = FontWeight.SemiBold, color = if (lit) Palette.onFocus else Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(tr(g.hint), fontSize = if (tv) 14.sp else 13.sp, color = if (lit) Palette.onFocus.copy(alpha = 0.7f) else Palette.secondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!tv && !selected) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.tertiary)
    }
}

/** TVs have no text size setting that apps can rely on. */
@Composable
private fun TextSizeSection() {
    if (!isTv()) return
    Section("Text size", "For reading from the couch. Everything in StreamForge changes at once.") {
        Choice("Text size", listOf(1f to "Normal", 1.15f to "Large", 1.3f to "Larger"), Settings.values.tvTextScale) { v -> upd { it.copy(tvTextScale = v) } }
    }
}

@Composable
private fun ArtworkSection() {
    if (!BuildConfig.TV_BUILD) return
    val context = LocalContext.current
    var none by remember { mutableStateOf(false) }
    Section("Screensaver", "Artwork from your library with the time. OK opens the title on screen.") {
        Choice("When StreamForge is left open", listOf(0 to "Never", 2 to "2 min", 5 to "5 min", 10 to "10 min"), Settings.values.tvArtworkMinutes) { v -> upd { it.copy(tvArtworkMinutes = v) } }
        SfButton("Use it as the TV's screensaver", { none = !com.mohamedt.streamforge.ui.screens.ArtworkDream.choose(context) }, icon = Icons.Filled.Tv)
        if (none) Text(tr("This TV doesn't let apps be its screensaver. The one above still works inside StreamForge."), color = Palette.secondary, fontSize = 16.sp)
    }
}

@Composable
private fun TorrentSection(s: SettingsValues) {
    Section("Torrent streaming", if (TorrServer.embeddedAvailable) "“On this device” runs TorrServer inside the app. “Remote” uses a TorrServer on your network or seedbox." else "This build has no on-device engine; use a TorrServer on your network.") {
        if (TorrServer.embeddedAvailable) Toggle("Use the on-device engine", s.torrentEmbedded) { v -> upd { it.copy(torrentEmbedded = v) } }
        if (!TorrServer.embedded) {
            var url by remember { mutableStateOf(s.remoteTorrServer) }
            var user by remember { mutableStateOf(s.torrServerUser) }
            var pass by remember { mutableStateOf(Settings.torrServerPassword) }
            Field("TorrServer address, e.g. http://192.168.1.10:8090", url) { url = it; upd { v -> v.copy(remoteTorrServer = it) } }
            Field("Username (optional)", user) { user = it; upd { v -> v.copy(torrServerUser = it) } }
            Field("Password (optional)", pass, secret = true) { pass = it; Settings.torrServerPassword = it }
        } else {
            Choice("RAM cache", listOf(128 to "128 MB", 256 to "256 MB", 512 to "512 MB", 1024 to "1 GB"), s.torrCacheMb) { v -> upd { it.copy(torrCacheMb = v) } }
        }
    }
}

@Composable
private fun MetadataSection(s: SettingsValues) {
    Section("Metadata", "A free TMDB key (themoviedb.org) adds artwork, cast, trailers, trending, collections and person pages. " +
        "A free OMDb key (omdbapi.com) adds IMDb, Rotten Tomatoes and Metacritic scores." +
        (if (Settings.hasBuiltInKeys) " This build has its own keys: leave a field empty to use them, or enter yours to override." else "")) {
        var key by remember { mutableStateOf(Settings.tmdbKey) }
        Field("TMDB API key or read token", key, secret = true) { key = it; Settings.tmdbKey = it }
        var omdbKey by remember { mutableStateOf(Settings.omdbKey) }
        Field("OMDb API key", omdbKey, secret = true) { omdbKey = it; Settings.omdbKey = it }
        Field("Language (ISO code)", s.metadataLanguage) { v -> upd { it.copy(metadataLanguage = v) } }
        Toggle("Hide adult content", s.hideAdult) { v -> upd { it.copy(hideAdult = v) }; DispatcharrRepo.reapplyFilters() }
    }
}

@Composable
private fun PlayerSection(s: SettingsValues) {
    Section("Player") {
        Choice("Decoding", listOf("mediacodec" to "Hardware", "mediacodec-copy" to "Hardware (compatible)", "no" to "Software"), s.hwdec) { v -> upd { it.copy(hwdec = v) } }
        if (isTv()) Toggle("Match frame rate (the screen may go black for a moment when a film starts)", s.matchFrameRate) { v -> upd { it.copy(matchFrameRate = v) } }
        Choice("Skip interval", listOf(5 to "5s", 10 to "10s", 15 to "15s", 30 to "30s"), s.seekStep) { v -> upd { it.copy(seekStep = v) } }
        Choice("Preview pictures while seeking", listOf("off" to "Off", "auto" to "Automatic", "all" to "Always"), s.seekPreviews) { v -> upd { it.copy(seekPreviews = v) } }
        Text(tr("Automatic shows them for downloads, direct links and torrents that are well ahead. Always also covers films on your server; it opens a second connection, which some providers don't allow."), fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
        Toggle("Autoplay next episode", s.autoplayNext) { v -> upd { it.copy(autoplayNext = v) } }
        Toggle("Show “Skip Intro” (TheIntroDB, chapters, your markers)", s.skipIntros) { v -> upd { it.copy(skipIntros = v) } }
        Toggle("Skip intros automatically", s.autoSkip) { v -> upd { it.copy(autoSkip = v) } }
        Toggle("Night mode (compress loud scenes)", s.nightMode) { v -> upd { it.copy(nightMode = v) } }
        Choice("Live quality", listOf("auto" to "Automatic", "best" to "Highest"), s.liveQuality) { v -> upd { it.copy(liveQuality = v) } }
        Choice("Live rewind buffer", listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 60 to "60 min"), s.timeshiftMinutes) { v -> upd { it.copy(timeshiftMinutes = v) } }
        Choice("Maximum quality", listOf(2160 to "4K", 1080 to "1080p", 720 to "720p"), s.maxResolution) { v -> upd { it.copy(maxResolution = v) } }
        Toggle("Hide CAM / telesync releases", s.excludeCam) { v -> upd { it.copy(excludeCam = v) } }
        Toggle("Switch source when one fails", s.autoSwitchSource) { v -> upd { it.copy(autoSwitchSource = v) } }
        SourcePreferenceChoices()
        Toggle("Play trailers on Home and title pages (never on mobile data)", s.trailerAutoplay) { v -> upd { it.copy(trailerAutoplay = v) } }
        Field("Preferred audio language", s.audioLanguage) { v -> upd { it.copy(audioLanguage = v) } }
        Field("Preferred subtitle language", s.subtitleLanguage) { v -> upd { it.copy(subtitleLanguage = v) } }
        Toggle("Turn on subtitles automatically", s.autoSubtitles) { v -> upd { it.copy(autoSubtitles = v) } }
        Toggle("Line up addon subtitles with the voices", s.subtitleSync) { v -> upd { it.copy(subtitleSync = v) } }
        Field("Custom User-Agent (optional)", s.userAgent) { v -> upd { it.copy(userAgent = v) } }
    }
}

@Composable
private fun SubtitleSection(s: SettingsValues) {
    Section("Subtitle style") {
        Choice("Size", listOf(0.8f to "Small", 1.0f to "Normal", 1.25f to "Large", 1.5f to "Huge"), s.subtitleScale) { v -> upd { it.copy(subtitleScale = v) } }
        Choice("Colour", listOf("#FFFFFFFF" to "White", "#FFFFE45C" to "Yellow", "#FF7CF0FF" to "Cyan", "#FFB7FF8A" to "Green"), s.subtitleColor) { v -> upd { it.copy(subtitleColor = v) } }
        Toggle("Background box", s.subtitleBackground) { v -> upd { it.copy(subtitleBackground = v) } }
        Toggle("Bold", s.subtitleBold) { v -> upd { it.copy(subtitleBold = v) } }
        Choice("Position", listOf(100 to "Bottom", 92 to "Raised", 80 to "Higher"), s.subtitlePosition) { v -> upd { it.copy(subtitlePosition = v) } }
    }
}

@Composable
private fun LiveTvSection(s: SettingsValues) {
    Section("Live TV") {
        Toggle("Show channel numbers", s.showChannelNumbers) { v -> upd { it.copy(showChannelNumbers = v) } }
        Choice("Guide days", listOf(1 to "1 day", 3 to "3 days", 7 to "7 days"), s.guideDays) { v -> upd { it.copy(guideDays = v) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (GuideRepo.updatedAt > 0) "Guide: ${GuideRepo.programmeCount} programmes, updated ${timeText(GuideRepo.updatedAt)}" else "Guide not downloaded yet",
                Modifier.weight(1f), fontSize = if (isTv()) 16.sp else 13.sp, color = Palette.secondary)
            ActionText(onClick = { GuideRepo.refresh() }) { Text(if (GuideRepo.refreshing) "Updating…" else "Refresh guide") }
        }
        GuideRepo.lastError?.let { Text(it, color = Palette.live, fontSize = if (isTv()) 15.sp else 12.sp) }
    }
}

@Composable
private fun AboutSection(s: SettingsValues) {
    Section("About") {
        Text("StreamForge for Android · ${com.mohamedt.streamforge.BuildConfig.VERSION_NAME}")
        val context = LocalContext.current
        val update = Updates.available
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(updateStatus() ?: when {
                update == null -> if (Updates.checkedAt > 0) tr("You have the latest version.") + " " + tr("Last checked: %s", timeText(Updates.checkedAt)) else tr("Updates come from GitHub.")
                !Updates.ready -> tr("Version %s is out", update.name)
                Updates.silent() -> tr("Version %s is ready. Update now, or it installs by itself after you leave the app.", update.name)
                else -> tr("Version %s is ready.", update.name)
            }, Modifier.weight(1f).padding(end = 12.dp), fontSize = if (isTv()) 16.sp else 13.sp, color = Palette.secondary)
            // Stays in place while something is going on, so the remote doesn't lose it.
            ActionText(onClick = { if (update != null) Updates.updateNow(context) else Updates.check() }) { Text(tr(if (update != null) "Update now" else "Check for updates")) }
        }
        Toggle("Update automatically", s.autoUpdate) { Updates.setAutomatic(it) }
        if (s.autoUpdate) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr(when {
                    !Updates.allowed -> "Android first wants you to allow StreamForge to install its updates."
                    android.os.Build.VERSION.SDK_INT >= 31 -> "New versions download by themselves and install when nothing is playing."
                    else -> "New versions download by themselves. This version of Android asks you to confirm each one."
                }), Modifier.weight(1f).padding(end = 12.dp), fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
                if (!Updates.allowed) ActionText(onClick = { Updates.openSwitch(context) }) { Text(tr("Allow")) }
            }
        }
        Toggle("Tell me about new versions", s.updateAlerts) { v -> upd { it.copy(updateAlerts = v) } }
        com.mohamedt.streamforge.library.WatchNext.status?.let { Text(it, color = Palette.secondary, fontSize = 16.sp) }
        Text("Player: libmpv · Torrents: TorrServer", color = Palette.secondary, fontSize = if (isTv()) 16.sp else 13.sp)
        Text("StreamForge plays content from servers and addons you configure. It doesn't host or provide any content.", color = Palette.secondary, fontSize = if (isTv()) 15.sp else 12.sp)
    }
}

@Composable
private fun DownloadSection(s: SettingsValues) {
    val context = LocalContext.current
    Section("Downloads", "Downloaded films and episodes are listed under Activity.") {
        Toggle("Download on Wi-Fi only", s.downloadWifiOnly) { v -> upd { it.copy(downloadWifiOnly = v) }; AutoDownloads.schedule(context) }
    }
    val following = AutoDownloads.series
    Section("Automatic episode downloads", "On a series page, tap Auto-download. The next unwatched episodes are then kept here, and new ones arrive after they come out. Torrents can't be downloaded this way on Android.") {
        Choice("Episodes to keep", listOf(1 to "1", 2 to "2", 3 to "3", 5 to "5", 10 to "10"), s.autoDownloadCount) { v -> upd { it.copy(autoDownloadCount = v) }; AutoDownloads.check(context) }
        Choice("Largest file", listOf(2 to "2 GB", 4 to "4 GB", 8 to "8 GB", 0 to "No limit"), s.autoDownloadMaxGb) { v -> upd { it.copy(autoDownloadMaxGb = v) } }
        Toggle("Delete them once watched", s.autoDeleteWatched) { v -> upd { it.copy(autoDeleteWatched = v) } }
        following.forEach { a ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.item.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    a.note?.let { Text(tr(it), fontSize = 12.sp, color = Palette.secondary) }
                }
                ActionText(onClick = { AutoDownloads.set(context, a.item, false) }) { Text(tr("Turn off"), color = Palette.live) }
            }
        }
    }
}

@Composable
private fun DispatcharrSection() {
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(DispatcharrRepo.servers.isEmpty()) }
    var mode by remember { mutableStateOf(AuthMode.ACCOUNT) }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var xc by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var managedRemoval by remember { mutableStateOf<ManagedRemoval?>(null) }
    managedRemoval?.let { ManagedRemovalDialog(it) { managedRemoval = null } }

    Section("Dispatcharr", "Account login uses your Dispatcharr username and password (or an API key); no XC password is needed. If your user has one, the app reads it automatically (admins get one created) and uses Xtream Codes, including catch-up. Without one, live TV, the guide, movies, series and DVR come through Dispatcharr's own API.") {
        DispatcharrRepo.servers.forEach { server ->
            Row(Modifier.fillMaxWidth().card({ DispatcharrRepo.activate(server.id) }).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(server.name + if (server.id == DispatcharrRepo.active?.id) "  ✓" else "", fontWeight = FontWeight.Bold)
                    Text("${server.username} @ ${server.baseUrl} · ${server.authMode.name.lowercase().replace('_', ' ')}" +
                        if (server.usesRestStreaming) " · API streaming (no catch-up)" else "", fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
                }
                ActionText(onClick = {
                    // Servers the sync-server admin set up ask first ("Set up by your server").
                    managedRemoval = ServerSync.managedRemoval("servers", server.id.lowercase(), server.name) { DispatcharrRepo.remove(server) }
                    if (managedRemoval == null) DispatcharrRepo.remove(server)
                }) { Text(tr("Remove"), color = Palette.live) }
            }
        }
        if (DispatcharrRepo.isConfigured) {
            Text("${DispatcharrRepo.channels.size} channels · ${DispatcharrRepo.movieItems.size} movies · ${DispatcharrRepo.seriesItems.size} series",
                fontSize = if (isTv()) 16.sp else 13.sp, color = Palette.secondary)
            Row {
                ActionText(onClick = { DispatcharrRepo.refreshAll(true) }) { Text(tr("Refresh library")) }
                ActionText(onClick = { adding = !adding }) { Text(if (adding) "Cancel" else "Add server") }
            }
        }
        if (adding) {
            Choice("Sign in with", listOf(AuthMode.ACCOUNT to "Account", AuthMode.API_KEY to "API key", AuthMode.XC to "XC credentials"), mode) { mode = it }
            Field("Address, e.g. http://192.168.1.10:9191", url) { url = it }
            if (mode != AuthMode.API_KEY) Field("Username", user) { user = it }
            when (mode) {
                AuthMode.ACCOUNT -> Field("Password", password, secret = true) { password = it }
                AuthMode.API_KEY -> Field("API key", apiKey, secret = true) { apiKey = it }
                AuthMode.XC -> {
                    Field("XC password", xc, secret = true) { xc = it }
                    Field("Web password (optional, for DVR)", password, secret = true) { password = it }
                }
            }
            ActionPrimary(enabled = !busy && url.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Palette.accent), onClick = {
                busy = true
                message = null
                scope.launch {
                    val draft = Server(name = com.mohamedt.streamforge.core.normalizedBase(url)?.substringAfter("://")?.substringBefore(":") ?: "Dispatcharr",
                        baseUrl = url.trim(), username = user.trim(), authMode = mode)
                    message = runCatching { DispatcharrRepo.connect(draft, xc, password, apiKey) }.fold({ adding = false; it }, { it.message ?: "Couldn't connect" })
                    busy = false
                }
            }) { Text(if (busy) "Connecting…" else "Connect") }
        }
        message?.let { Text(it, color = Palette.accent, fontSize = if (isTv()) 16.sp else 13.sp) }
    }
}

@Composable
private fun AddonsSection() {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var managedRemoval by remember { mutableStateOf<ManagedRemoval?>(null) }
    managedRemoval?.let { ManagedRemovalDialog(it) { managedRemoval = null } }
    Section("Stremio addons", "Paste any addon manifest link (https://…/manifest.json or stremio://…). Configure addons on their website first, then paste the configured link. Addons higher in the list are asked first.") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SfTextField(url, { url = it }, "Addon URL", Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            ActionText(onClick = {
                scope.launch { message = runCatching { Addons.install(url) }.fold({ url = ""; "Installed ${it.name}" }, { it.message ?: "Couldn't install" }) }
            }) { Text(tr("Install")) }
        }
        message?.let { Text(it, color = Palette.accent, fontSize = if (isTv()) 16.sp else 13.sp) }
        Addons.addons.forEach { a ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.name, fontWeight = FontWeight.Bold)
                    Text(listOfNotNull(if (a.catalogs.isNotEmpty()) "Catalogs" else null, if (a.hasStreams) "Streams" else null,
                        if (a.hasSubtitles) "Subtitles" else null).joinToString(" · ") + (a.version?.let { "  v$it" } ?: ""), fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
                }
                ActionText(onClick = { Addons.move(a, true) }) { Text("↑") }
                ActionText(onClick = { Addons.move(a, false) }) { Text("↓") }
                SettingSwitch(a.enabled) { Addons.setEnabled(a, it) }
                ActionText(onClick = {
                    // Addons the sync-server admin set up ask first ("Set up by your server").
                    managedRemoval = ServerSync.managedRemoval("addons", Addons.manifestUrl(a), a.name) { Addons.remove(a) }
                    if (managedRemoval == null) Addons.remove(a)
                }) { Text("✕", color = Palette.live) }
            }
        }
    }
}

/** Joining others who watch the same title, through the sync server. */
@Composable
private fun WatchPartySection() {
    val scope = rememberCoroutineScope()
    val nav = LocalNav.current
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val room = WatchParty.room
    Section("Watch together", "Play, pause and seeking are shared. Start one from the player under More, then give the others the code. " +
        "Everyone needs an account on this sync server and their own source for the title. Movies and episodes only.") {
        if (room == null) {
            Field("Code, e.g. K7Q-4MX", code) { code = it }
            ActionPrimary(enabled = !busy && code.isNotBlank(), onClick = {
                busy = true
                message = null
                scope.launch {
                    try {
                        val joined = WatchParty.join(code)
                        code = ""
                        nav.push(Screen.Detail(joined.item.toItem()))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        message = e.message ?: "Couldn't join"
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (busy) "Joining…" else "Join") }
        } else {
            Text("${room.item.label} · ${room.code}", fontWeight = FontWeight.SemiBold)
            Text("In the room: ${room.people}. Pick a source for this title and it follows along.", color = Palette.secondary)
            Row {
                ActionPrimary(onClick = { nav.push(Screen.Detail(room.item.toItem())) }) { Text("Open") }
                ActionText(onClick = { WatchParty.leave() }) { Text("Leave") }
            }
        }
        (message ?: WatchParty.notice)?.let { Text(it, color = Palette.accent, fontSize = if (isTv()) 16.sp else 13.sp) }
    }
}

/** Sign-in to the user's own Jellyfin and Plex servers. */
@Composable
private fun MediaServersSection() {
    val scope = rememberCoroutineScope()
    val nav = LocalNav.current
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf<Plex.Pin?>(null) }
    var plexJob by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val small = if (isTv()) 16.sp else 13.sp
    Section("Jellyfin and Plex", "Your own servers. Their movies and series show on Home, and their files are offered as sources on every details page. " +
        "Titles need an IMDb or TMDB match on the server. Watching here doesn't update what the server shows as watched.") {
        MediaServers.accounts.forEach { server ->
            Text("${server.name} (${server.kind.label})", fontWeight = FontWeight.SemiBold)
            val hidden = MediaServers.unmatchedCount(server)
            Text(MediaServers.errors[server.id] ?: if (!MediaServers.isLoaded(server)) "Loading the library…" else
                "${MediaServers.items(server).size} titles" + if (hidden > 0) ", $hidden without an IMDb or TMDB match not shown" else "",
                color = if (server.id in MediaServers.errors) Palette.live else Palette.secondary, fontSize = small)
            Row {
                ActionText(onClick = { nav.push(Screen.MediaServer(server.id)) }) { Text("Browse") }
                ActionText(onClick = { scope.launch { MediaServers.refresh(server, force = true) } }) { Text("Refresh") }
                ActionText(onClick = { MediaServers.remove(server) }) { Text("Remove") }
            }
        }
        val code = pin
        if (code != null) {
            Text("Open plex.tv/link on any device and enter:")
            Text(code.code, fontSize = 34.sp, fontWeight = FontWeight.Black, color = Palette.accent)
            ActionText(onClick = { plexJob?.cancel(); pin = null }) { Text("Cancel") }
        } else {
            Field("Jellyfin address, e.g. http://192.168.1.10:8096", address) { address = it }
            Field("Jellyfin username", user) { user = it }
            Field("Jellyfin password", password, secret = true) { password = it }
            Row {
                ActionPrimary(enabled = !busy && address.isNotBlank() && user.isNotBlank(), onClick = {
                    busy = true
                    message = null
                    scope.launch {
                        message = try {
                            MediaServers.addJellyfin(address, user, password)
                            password = ""
                            "Signed in"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            e.message ?: "Couldn't sign in"
                        }
                        busy = false
                    }
                }) { Text(if (busy) "Signing in…" else "Add Jellyfin") }
                ActionText(enabled = !busy, onClick = {
                    busy = true
                    message = null
                    plexJob = scope.launch {
                        message = try {
                            val p = MediaServers.requestPlexPin()
                            pin = p
                            MediaServers.finishPlex(p)
                            "Signed in"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            e.message ?: "Couldn't sign in"
                        } finally {
                            pin = null
                            busy = false
                        }
                    }
                }) { Text("Add Plex") }
            }
        }
        message?.let { Text(it, color = Palette.accent, fontSize = small) }
    }
}

/** Everything on one Jellyfin or Plex server, newest first. */
@Composable
fun MediaServerScreen(accountId: String) {
    val server = MediaServers.accounts.firstOrNull { it.id == accountId } ?: return
    val items = MediaServers.items(server)
    var kind by rememberSaveable { mutableStateOf(MediaType.MOVIE) }
    LaunchedEffect(accountId) { MediaServers.refresh(server) }
    val shown = remember(items, kind) { items.filter { it.type == kind } }
    PosterGrid(shown) {
        Column {
            PageTitle(server.name)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Movies", kind == MediaType.MOVIE) { kind = MediaType.MOVIE }
                Chip("Series", kind == MediaType.SERIES) { kind = MediaType.SERIES }
            }
            val note = MediaServers.errors[accountId] ?: when {
                !MediaServers.isLoaded(server) -> "Loading the library…"
                shown.isEmpty() -> "Nothing here yet"
                else -> null
            }
            note?.let { Text(it, color = Palette.secondary, modifier = Modifier.padding(top = 12.dp)) }
        }
    }
}

/** Control D DNS for live TV only. */
@Composable
private fun ControlDSection() {
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(ControlD.current) }
    var paused by remember { mutableStateOf(ControlD.isPaused) }
    var text by remember { mutableStateOf(saved) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    Section("Control D DNS", "For live TV only, on this device: channels, catch-up and recording a channel. Torrents, films, series and downloads " +
        "keep the device's own DNS. If Control D can't be reached, channels don't fall back to another DNS.") {
        Field("Resolver ID or link, e.g. abcd1234", text) { text = it }
        Row {
            ActionPrimary(enabled = !busy && text.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Palette.accent), onClick = {
                busy = true
                message = null
                scope.launch {
                    message = runCatching { withContext(Dispatchers.IO) { ControlD.enable(text) } }
                        .fold({ "Control D is on" }, { it.message ?: "Couldn't turn on Control D" })
                    saved = ControlD.current
                    paused = ControlD.isPaused
                    busy = false
                }
            }) { Text(if (busy) "Checking…" else if (saved.isEmpty()) "Check and turn on" else "Check and update") }
            if (paused) ActionText(enabled = !busy, onClick = {
                ControlD.resume()
                paused = false
                message = "Control D is on"
            }) { Text("Turn back on") }
            if (saved.isNotEmpty()) ActionText(enabled = !busy, onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { ControlD.disable() }
                    paused = false
                    saved = ""
                    message = "Control D is off"
                }
            }) { Text("Turn off") }
        }
        (message ?: if (paused) "Off until StreamForge starts again" else if (saved.isNotEmpty()) "On: $saved" else null)?.let { Text(it, color = Palette.accent, fontSize = if (isTv()) 16.sp else 13.sp) }
    }
}

@Composable
fun RecordingsScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var list by remember { mutableStateOf<List<com.mohamedt.streamforge.dispatcharr.DispatcharrRest.Recording>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val rest = DispatcharrRepo.restClient()
        if (rest == null) { if (!ServerSync.signedIn) error = "Sign in with your Dispatcharr account or your sync server to see recordings." }
        else runCatching { rest.recordings() }.onSuccess { list = it }.onFailure { error = it.message }
    }
    val scope = rememberCoroutineScope()
    var synced by remember { mutableStateOf<List<com.mohamedt.streamforge.sync.ServerRecording>>(emptyList()) }
    var syncedError by remember { mutableStateOf<String?>(null) }
    var rules by remember { mutableStateOf<List<com.mohamedt.streamforge.sync.RecordRule>>(emptyList()) }
    val reload: suspend () -> Unit = {
        runCatching { com.mohamedt.streamforge.sync.ServerExtras.rules() }.onSuccess { rules = it } // an older server has none
        runCatching { com.mohamedt.streamforge.sync.ServerExtras.recordings() }.onSuccess { synced = it; syncedError = null }.onFailure { syncedError = it.message }
    }
    LaunchedEffect(ServerSync.signedIn, com.mohamedt.streamforge.sync.ServerExtras.recordingsRevision) {
        // Also while nothing changes: the size of a running recording grows.
        while (ServerSync.signedIn) { reload(); kotlinx.coroutines.delay(15_000) }
    }
    val tv = isTv()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = if (tv) PaddingValues(horizontal = Dims.gutter(), vertical = Dims.overscanY) else PaddingValues(Dims.gutter()),
        verticalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 8.dp)) {
        item { PageTitle("Recordings") }
        if (rules.isNotEmpty()) item { Text("Series", fontWeight = FontWeight.SemiBold, fontSize = if (tv) 20.sp else 16.sp) }
        items(rules, key = { "rule-${it.id}" }) { r ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(12.dp)) {
                    Text(r.title, fontWeight = FontWeight.SemiBold)
                    Text("${r.channel} · ${r.planned} planned" + if (r.error.isEmpty()) "" else " · ${r.error}",
                        fontSize = if (tv) 15.sp else 12.sp, color = Palette.secondary)
                }
                ActionText(onClick = {
                    scope.launch {
                        runCatching { com.mohamedt.streamforge.sync.ServerExtras.delete(r) }.onFailure { syncedError = it.message }
                        reload()
                    }
                }) { Text("Stop") }
            }
        }
        if (synced.isNotEmpty() || syncedError != null) {
            item { Text("On your sync server", fontWeight = FontWeight.SemiBold, fontSize = if (tv) 20.sp else 16.sp) }
            syncedError?.let { item { Text(it, color = Palette.secondary) } }
        }
        items(synced, key = { it.id }) { r ->
            val running = r.status == "recording"
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).card({
                    if (r.path.isNotEmpty()) Player.play(context, PlaybackRequest(
                        MediaItem("sync-recording:${r.id}", MediaType.OTHER, r.title, origin = Origin("recording")),
                        source = PlaybackSource("sync-rec:${r.id}", SourceKind.Direct(com.mohamedt.streamforge.sync.ServerExtras.url(r)), r.title, provider = r.channel)))
                }).background(Palette.surface).padding(12.dp)) {
                    Text(r.title, fontWeight = FontWeight.SemiBold)
                    val state = when (r.status) {
                        "scheduled" -> "Scheduled · "
                        "recording" -> "Recording now · "
                        "failed" -> "Failed · "
                        "partial" -> "Not complete · "
                        else -> ""
                    }
                    Text(state + "${r.channel} · " +
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(r.startAt)) +
                        (if (r.bytes > 0) " · ${r.bytes.byteText()}" else "") + if (r.error.isEmpty()) "" else " · ${r.error}",
                        fontSize = if (tv) 15.sp else 12.sp, color = Palette.secondary)
                }
                ActionText(onClick = {
                    scope.launch {
                        runCatching {
                            if (running) com.mohamedt.streamforge.sync.ServerExtras.stop(r) else com.mohamedt.streamforge.sync.ServerExtras.delete(r)
                        }.onFailure { syncedError = it.message }
                        if (running) kotlinx.coroutines.delay(1000)
                        reload()
                    }
                }) { Text(if (running) "Stop" else if (r.status == "scheduled") "Cancel" else "Delete") }
            }
        }
        val local = LiveRecorder.recordings
        if (local.isNotEmpty() || LiveRecorder.notice != null) {
            item { Text("On this device", fontWeight = FontWeight.SemiBold, fontSize = if (tv) 20.sp else 16.sp) }
            LiveRecorder.notice?.let { item { Text(it, color = Palette.secondary) } }
        }
        items(local, key = { it.id }) { r ->
            val recording = LiveRecorder.active?.id == r.id
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).card({
                    if (!recording) Player.play(context, PlaybackRequest(
                        MediaItem("local-recording:${r.id}", MediaType.OTHER, r.title, poster = r.icon, origin = Origin("recording")),
                        source = PlaybackSource("local-rec:${r.id}", SourceKind.Direct(LiveRecorder.file(r).absolutePath), r.title, provider = r.channel)))
                }).background(Palette.surface).padding(12.dp)) {
                    Text(r.title, fontWeight = FontWeight.SemiBold)
                    Text((if (recording) "Recording now · " else "") + "${r.channel} · " +
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(r.startedAt)) +
                        if (recording) "" else " · ${r.bytes.byteText()}", fontSize = if (tv) 15.sp else 12.sp, color = Palette.secondary)
                }
                ActionText(onClick = { if (recording) LiveRecorder.stop() else LiveRecorder.delete(r) }) { Text(if (recording) "Stop" else "Delete") }
            }
        }
        if (local.isNotEmpty() || synced.isNotEmpty()) if (list.isNotEmpty() || error != null) item { Text("In Dispatcharr", fontWeight = FontWeight.SemiBold, fontSize = if (tv) 20.sp else 16.sp) }
        error?.let { item { Text(it, color = Palette.live) } }
        items(list, key = { it.id }) { r ->
            val upcoming = r.start > System.currentTimeMillis()
            Row(Modifier.fillMaxWidth().card({
                if (!upcoming) com.mohamedt.streamforge.player.Player.play(context, com.mohamedt.streamforge.player.PlaybackRequest(
                    com.mohamedt.streamforge.core.MediaItem("recording:${r.id}", com.mohamedt.streamforge.core.MediaType.OTHER, r.title,
                        origin = com.mohamedt.streamforge.core.Origin("recording", r.id)),
                    source = com.mohamedt.streamforge.player.PlaybackSource("rec:${r.id}", com.mohamedt.streamforge.player.SourceKind.Recording(r.id), r.title, provider = "DVR")))
            }).background(Palette.surface).padding(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(r.title, fontWeight = FontWeight.SemiBold)
                    Text((if (upcoming) "Scheduled · " else "") + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(r.start)),
                        fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
                }
            }
        }
    }
}


/** What the source start-time estimates are based on, with a manual speed test. */
@Composable
private fun SpeedSection() {
    val est = com.mohamedt.streamforge.torrent.StartEstimator
    @Suppress("UNUSED_VARIABLE") val v = est.version
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val key = est.profileKey(false)
    val tKey = est.profileKey(true)
    Section("Start-time estimates", "Sources show how fast they should start and warn when they may buffer, using seeders, file size, your connection and speeds learned from what you play on each network. The test downloads about 27 MB.") {
        Text("Network: ${key.replaceFirstChar { it.uppercase() }}", color = Palette.secondary)
        Text("Connection speed: " + (est.capacity(key)?.let { "${Math.round(it * 8 / 1e6)} Mbps (${it.toLong().byteText()}/s)" } ?: "Not measured yet"),
            color = Palette.secondary)
        if (est.sessions(tKey) > 0) Text("Torrent sessions learned: ${est.sessions(tKey)}", color = Palette.secondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            ActionPrimary(onClick = {
                testing = true; failed = false
                scope.launch { failed = est.runSpeedTest() == null; testing = false }
            }, enabled = !testing) { Text(if (testing) "Testing…" else "Test connection speed") }
            ActionText(onClick = { est.reset() }) { Text("Reset learned speeds") }
        }
        if (failed) Text("Speed test failed. Check your connection.", color = androidx.compose.ui.graphics.Color(0xFFF87171), fontSize = if (isTv()) 15.sp else 12.sp)
    }
}

// MARK: Sync server

private enum class SyncPanel { DEVICES, APPROVE, PASSWORD }

private fun dateTimeText(ms: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))

private fun platformLabel(platform: String): String = when (platform) {
    "ios" -> "iPhone"
    "ipados" -> "iPad"
    "tvos" -> "Apple TV"
    "android" -> "Android"
    "androidtv" -> "Android TV"
    "web" -> "Web"
    else -> platform
}

private const val SYNC_FOOTER = "Keeps Continue Watching, watched marks, favourites, addons, Dispatcharr servers and settings in step " +
    "across your devices through your own StreamForge sync server. Everything also stays on this device, and signing out keeps it."

@Composable
private fun SyncServerSection() {
    if (ServerSync.signedIn) SyncSignedIn() else SyncSignIn()
}

@Composable
private fun SyncSignIn() {
    val tv = isTv()
    val scope = rememberCoroutineScope()
    // Comes with the home sync server filled in (still editable); its other address is tried too.
    var url by remember { mutableStateOf(ServerSync.serverUrl.ifEmpty { com.mohamedt.streamforge.sync.HomeServer.ADDRESSES.first() }) }
    // TVs default to the pairing code (no typing a password with a remote).
    var pairMode by remember { mutableStateOf(tv) }
    var user by remember { mutableStateOf(ServerSync.username) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    // Making an account; [unknown] is the name that signing in didn't find.
    var creating by remember { mutableStateOf(false) }
    var unknown by remember { mutableStateOf<String?>(null) }
    val pairing = ServerSync.pairing

    Section("Sync server", SYNC_FOOTER) {
        ServerSync.signOutReason?.let { Text(it, color = Palette.live, fontSize = if (isTv()) 16.sp else 13.sp) }
        if (pairing != null) {
            Text("Pairing code", color = Palette.secondary)
            Text(pairing.code, fontSize = if (tv) 64.sp else 44.sp, fontWeight = FontWeight.Black, letterSpacing = 6.sp)
            Text("On your phone open StreamForge → Settings → Sync server → Approve a TV code, or open ${pairing.serverUrl} in a browser, sign in and approve the code there.",
                fontSize = if (isTv()) 16.sp else 13.sp, color = Palette.secondary)
            Text(pairing.failed ?: "Waiting for approval…", color = if (pairing.failed != null) Palette.live else Palette.accent, fontSize = if (isTv()) 16.sp else 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (pairing.failed != null) {
                    ActionPrimary(onClick = { ServerSync.startPairing(pairing.serverUrl) }, colors = ButtonDefaults.buttonColors(containerColor = Palette.accent)) {
                        Text("Get a new code")
                    }
                }
                ActionText(onClick = { ServerSync.cancelPairing() }) { Text(tr("Cancel")) }
            }
        } else {
            Field("Server address, e.g. http://192.168.1.10:8484", url) { url = it }
            if (creating) {
                SyncCreateAccount(url, user, password, { user = it }, { password = it }) { creating = false; unknown = null; message = null }
                return@Section
            }
            if (pairMode) {
                ActionPrimary(enabled = url.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Palette.accent),
                    onClick = { message = null; ServerSync.startPairing(url) }) { Text("Get a pairing code") }
            } else {
                Field("Username", user) { user = it }
                Field("Password", password, secret = true) { password = it }
                ActionPrimary(enabled = !busy && url.isNotBlank() && user.isNotBlank() && password.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.accent), onClick = {
                        busy = true
                        message = null
                        unknown = null
                        scope.launch {
                            message = runCatching { ServerSync.signIn(url, user, password) }.fold({ password = ""; null }, {
                                if ((it as? com.mohamedt.streamforge.sync.SyncApiException)?.code == "no_account") { unknown = user.trim(); null }
                                else it.message ?: "Couldn't sign in"
                            })
                            busy = false
                        }
                    }) { Text(if (busy) "Signing in…" else "Sign in") }
                unknown?.let {
                    Text(tr("There is no account called %s yet. Check the spelling, or create it.", it), color = Palette.accent, fontSize = if (tv) 16.sp else 13.sp)
                }
            }
            ActionText(enabled = !busy && url.isNotBlank(), onClick = { creating = true; message = null }) { Text(tr("Create an account")) }
            ActionText(onClick = { pairMode = !pairMode; message = null }) {
                Text(if (pairMode) "Sign in with username and password instead" else "Use a pairing code instead (approve it from another device)")
            }
        }
        (message ?: ServerSync.pairMessage)?.let { Text(it, color = Palette.live, fontSize = if (isTv()) 16.sp else 13.sp) }
    }
}

/** A new account, made here instead of on the server's web page. */
@Composable
private fun SyncCreateAccount(url: String, user: String, password: String, onUser: (String) -> Unit, onPassword: (String) -> Unit, onCancel: () -> Unit) {
    val scope = rememberCoroutineScope()
    val small = if (isTv()) 16.sp else 13.sp
    var again by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var setup by remember { mutableStateOf<ServerSync.Setup?>(null) }
    LaunchedEffect(Unit) {
        runCatching { ServerSync.setup(url) }.onSuccess { setup = it }.onFailure { if (it is CancellationException) throw it; error = it.message }
    }
    Text(tr("Create an account"), fontWeight = FontWeight.Bold)
    if (setup?.canCreate == false) {
        Text(tr("This server doesn't take new accounts from here. Its admin can allow them in the dashboard, under Users, or add you there."), color = Palette.secondary, fontSize = small)
        ActionText(onClick = onCancel) { Text(tr("Back")) }
        return
    }
    Text(tr(if (setup?.needsSetup == true) "This server has no accounts yet. Yours will be its admin account."
        else "At least 8 characters. Your account has its own library, progress and settings."), color = Palette.secondary, fontSize = small)
    Field("Username", user, onChange = onUser)
    Field("Password", password, secret = true, onChange = onPassword)
    Field("Repeat the password", again, secret = true) { again = it }
    if (again.isNotEmpty() && again != password) Text(tr("The passwords don't match."), color = Palette.live, fontSize = small)
    Row(verticalAlignment = Alignment.CenterVertically) {
        ActionPrimary(enabled = !busy && user.isNotBlank() && password.length >= 8 && again == password,
            colors = ButtonDefaults.buttonColors(containerColor = Palette.accent), onClick = {
                busy = true
                error = null
                scope.launch {
                    error = runCatching { ServerSync.createAccount(url, user, password) }.exceptionOrNull()?.let { it.message ?: "Couldn't create the account" }
                    busy = false
                }
            }) { Text(tr("Create account")) }
        ActionText(enabled = !busy, onClick = onCancel) { Text(tr("Cancel")) }
    }
    error?.let { Text(it, color = Palette.live, fontSize = small) }
}

@Composable
private fun DashboardSection() {
    val nav = LocalNav.current
    Section("Dashboard", "Users, new accounts, addons, servers and backups. Only admins see this.") {
        ActionPrimary(onClick = { nav.push(Screen.Dashboard) }, colors = ButtonDefaults.buttonColors(containerColor = Palette.accent)) { Text(tr("Open the dashboard")) }
    }
}

@Composable
private fun SyncSignedIn() {
    val scope = rememberCoroutineScope()
    var panel by remember { mutableStateOf<SyncPanel?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    fun toggle(p: SyncPanel) {
        panel = if (panel == p) null else p
        message = null
    }

    Section("Sync server", SYNC_FOOTER) {
        Text(tr("Signed in as %s", ServerSync.username) + if (ServerSync.userRole == "admin") " (admin)" else "", fontWeight = FontWeight.Bold)
        Text("${ServerSync.serverName.ifEmpty { ServerSync.serverUrl }} · this device: ${ServerSync.deviceName}", fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
        Text("Status: ${ServerSync.status}", fontSize = if (isTv()) 16.sp else 13.sp)
        Text("Last sync: " + if (ServerSync.lastSyncAt > 0) dateTimeText(ServerSync.lastSyncAt) else "never", fontSize = if (isTv()) 16.sp else 13.sp, color = Palette.secondary)
        if (!ServerSync.canReadSecrets) {
            Text("This device doesn't send or receive passwords and API keys (no secrets access).", fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ActionPrimary(onClick = { ServerSync.syncNow() }, colors = ButtonDefaults.buttonColors(containerColor = Palette.accent)) { Text(tr("Sync now")) }
            if (ServerSync.homeUnreachable) {
                val context = androidx.compose.ui.platform.LocalContext.current
                ActionText(onClick = { com.mohamedt.streamforge.ui.openTailscale(context) }) { Text(tr("Open Tailscale")) }
            }
            ActionText(onClick = { toggle(SyncPanel.DEVICES) }) { Text(tr("Devices")) }
            ActionText(onClick = { toggle(SyncPanel.APPROVE) }) { Text("Approve a TV code") }
            ActionText(onClick = { toggle(SyncPanel.PASSWORD) }) { Text(tr("Change password")) }
            ActionText(onClick = { scope.launch { ServerSync.signOut() } }) { Text(tr("Sign out"), color = Palette.live) }
        }
        if (ServerSync.dismissedItems.isNotEmpty()) {
            Text("Removed from this account", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            Text("Set up for you by your server admin. You chose to continue without them on all your devices; restore one to get it back everywhere.",
                fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
            ServerSync.dismissedItems.forEach { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name)
                        Text(managedKindLabel(item.collection), fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
                    }
                    ActionText(onClick = { ServerSync.restoreDismissed(item) }) { Text(tr("Restore")) }
                }
            }
        }
        when (panel) {
            SyncPanel.DEVICES -> SyncDevicesPanel()
            SyncPanel.APPROVE -> SyncApprovePanel()
            SyncPanel.PASSWORD -> SyncPasswordPanel { done -> panel = null; message = done }
            null -> Unit
        }
        message?.let { Text(it, color = Palette.accent, fontSize = if (isTv()) 16.sp else 13.sp) }
    }
}

@Composable
private fun SyncDevicesPanel() {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    var confirmRevoke by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        error = runCatching { ServerSync.loadDevices() }.exceptionOrNull()?.message
        loaded = true
    }
    if (!loaded) Text("Loading devices…", color = Palette.secondary, fontSize = if (isTv()) 16.sp else 13.sp)
    ServerSync.devices.forEach { d: SyncDevice ->
        val isThis = d.current || d.id == ServerSync.deviceId
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Palette.surface).padding(10.dp)) {
            Text(d.name + if (isThis) "  (this device)" else "", fontWeight = FontWeight.Bold)
            Text(listOfNotNull(platformLabel(d.platform), d.scopes.joinToString(" / ").ifEmpty { null },
                d.lastSeenAt.takeIf { it > 0 }?.let { "seen ${dateTimeText(it)}" }, d.lastIp).joinToString(" · "),
                fontSize = if (isTv()) 15.sp else 12.sp, color = Palette.secondary)
            if (editing == d.id) {
                Field("Device name", newName) { newName = it }
                Row {
                    ActionText(onClick = {
                        scope.launch { error = runCatching { ServerSync.renameDevice(d.id, newName) }.fold({ editing = null; null }, { it.message }) }
                    }) { Text(tr("Save")) }
                    ActionText(onClick = { editing = null }) { Text(tr("Cancel")) }
                }
            } else {
                Row {
                    ActionText(onClick = { editing = d.id; newName = d.name; confirmRevoke = null }) { Text(tr("Rename")) }
                    ActionText(onClick = {
                        if (confirmRevoke != d.id) {
                            confirmRevoke = d.id
                        } else {
                            confirmRevoke = null
                            scope.launch { error = runCatching { ServerSync.revokeDevice(d.id) }.exceptionOrNull()?.message }
                        }
                    }) {
                        Text(if (confirmRevoke == d.id) "Press again to revoke" else if (isThis) "Revoke & sign out" else "Revoke", color = Palette.live)
                    }
                }
            }
        }
    }
    if (loaded && ServerSync.devices.isEmpty() && error == null) Text("No devices.", color = Palette.secondary, fontSize = if (isTv()) 16.sp else 13.sp)
    error?.let { Text(it, color = Palette.live, fontSize = if (isTv()) 16.sp else 13.sp) }
}

@Composable
private fun SyncApprovePanel() {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var secrets by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    Text("Enter the code your TV shows. The TV joins your account.", fontSize = if (isTv()) 16.sp else 13.sp, color = Palette.secondary)
    Field("Code, e.g. K7Q-4MX", code) { code = it }
    Toggle("Also share passwords and API keys with it", secrets) { secrets = it }
    ActionPrimary(enabled = !busy && code.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Palette.accent), onClick = {
        busy = true
        result = null
        scope.launch {
            result = runCatching { ServerSync.approvePairing(code, secrets) }.fold({ code = ""; it }, { it.message ?: "Couldn't approve the code" })
            busy = false
        }
    }) { Text(if (busy) "Approving…" else "Approve") }
    result?.let { Text(it, color = Palette.accent, fontSize = if (isTv()) 16.sp else 13.sp) }
}

@Composable
private fun SyncPasswordPanel(onDone: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Field("Current password", current, secret = true) { current = it }
    Field("New password", new, secret = true) { new = it }
    Field("Repeat new password", confirm, secret = true) { confirm = it }
    ActionPrimary(enabled = !busy && current.isNotEmpty() && new.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = Palette.accent), onClick = {
        if (new != confirm) {
            error = "The new passwords don't match"
        } else {
            busy = true
            error = null
            scope.launch {
                runCatching { ServerSync.changePassword(current, new) }
                    .onSuccess { onDone("Password changed") }
                    .onFailure { error = it.message ?: "Couldn't change the password" }
                busy = false
            }
        }
    }) { Text(if (busy) "Saving…" else "Change password") }
    error?.let { Text(it, color = Palette.live, fontSize = if (isTv()) 16.sp else 13.sp) }
}
