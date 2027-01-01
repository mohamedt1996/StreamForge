package com.mohamedt.streamforge.ui.screens

import androidx.compose.material3.IconButton
import com.mohamedt.streamforge.core.tr
import android.Manifest
import android.os.Build
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.MultiviewActivity
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.ChannelFilter
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.GuideRepo
import com.mohamedt.streamforge.dispatcharr.LiveMix
import com.mohamedt.streamforge.dispatcharr.LoadState
import com.mohamedt.streamforge.dispatcharr.Programme
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.library.Reminders
import com.mohamedt.streamforge.library.LiveRecorder
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.sync.ServerExtras
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.ui.ButtonKind
import com.mohamedt.streamforge.ui.ChannelLogo
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.EmptyState
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.LiveBadge
import com.mohamedt.streamforge.ui.Loading
import com.mohamedt.streamforge.ui.LocalNav
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.SearchField
import com.mohamedt.streamforge.ui.Pill
import com.mohamedt.streamforge.ui.ProgressLine
import com.mohamedt.streamforge.ui.PullRefresh
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.SfButton
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.SfTextField
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.isTv
import com.mohamedt.streamforge.ui.withText
import com.mohamedt.streamforge.ui.isWide
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface LiveFilter {
    data object Favorites : LiveFilter
    data object Recent : LiveFilter
    data object Sports : LiveFilter
    data object All : LiveFilter
    /** Not channels of a server: what the profile follows on YouTube. */
    data object YouTube : LiveFilter
    data class Category(val id: String) : LiveFilter

    companion object {
        /** Coming back from the guide or the player keeps the chosen group. */
        val Saver: Saver<LiveFilter, String> = Saver(
            { f -> when (f) { Favorites -> "favorites"; Recent -> "recent"; Sports -> "sports"; All -> "all"; YouTube -> "youtube"; is Category -> "c:${f.id}" } },
            { s -> when (s) { "favorites" -> Favorites; "recent" -> Recent; "sports" -> Sports; "all" -> All; "youtube" -> YouTube; else -> Category(s.removePrefix("c:")) } },
        )
    }
}

fun timeText(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

/** The channel the TV preview panel describes; only the panel reads it, so focus moves stay cheap. */
private class LiveFocus {
    var channel by mutableStateOf<Channel?>(null)
}

@Composable
fun LiveScreen() {
    val nav = LocalNav.current
    val context = LocalContext.current
    val tv = isTv()
    var filter by rememberSaveable(stateSaver = LiveFilter.Saver) { mutableStateOf<LiveFilter>(if (Library.favoriteChannels.isNotEmpty()) LiveFilter.Favorites else LiveFilter.All) }
    var narrow by rememberSaveable(stateSaver = ChannelFilterSaver) { mutableStateOf(ChannelFilter()) }
    var narrowing by remember { mutableStateOf(false) }
    var programmeFor by remember { mutableStateOf<Channel?>(null) }
    var numberEntry by remember { mutableStateOf("") }

    // Categories belong to one server or playlist, and so do the countries and languages in it.
    var source by rememberSaveable { mutableStateOf(DispatcharrRepo.activeId) }
    LaunchedEffect(DispatcharrRepo.activeId) {
        if (source == DispatcharrRepo.activeId) return@LaunchedEffect // only came back to this page
        source = DispatcharrRepo.activeId
        if (filter is LiveFilter.Category) filter = LiveFilter.All
        narrow = narrow.copy(picks = emptyMap())
    }

    when {
        !DispatcharrRepo.isConfigured -> { WithoutServer(); return }
        DispatcharrRepo.liveState is LoadState.Failed && DispatcharrRepo.channels.isEmpty() -> {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.padding(horizontal = if (tv) Dims.gutter() else 12.dp, vertical = 8.dp)) { SourceButton() }
                EmptyState("Couldn't load channels", (DispatcharrRepo.liveState as LoadState.Failed).message, "Retry") { DispatcharrRepo.refreshAll(true) }
            }
            return
        }
        DispatcharrRepo.channels.isEmpty() && DispatcharrRepo.liveState == LoadState.Loaded ->
            { EmptyState("No channels here", if (Profiles.kidsMode) "Your server has no channel group for kids." else "Your server has no channels."); return }
        DispatcharrRepo.channels.isEmpty() -> { Loading("Loading channels…"); return }
    }

    // Switching to a kids profile while it is open.
    LaunchedEffect(Profiles.kidsMode) { if (filter == LiveFilter.YouTube && Profiles.kidsMode) filter = LiveFilter.All }

    val inGroup: List<Channel> = remember(filter, DispatcharrRepo.channels, Library.favoriteChannels, Library.recentChannels, GuideRepo.programmes) {
        when (val f = filter) {
            LiveFilter.Favorites -> Library.favoriteChannels.mapNotNull { DispatcharrRepo.channel(it) }
            LiveFilter.Recent -> Library.recentChannels.mapNotNull { DispatcharrRepo.channel(it) }
            LiveFilter.Sports -> DispatcharrRepo.channels.filter { GuideRepo.isSportsChannel(it) }
            LiveFilter.YouTube -> emptyList()
            LiveFilter.All -> DispatcharrRepo.channels.filter { !Library.isHidden("live:${it.categoryId}") }
            is LiveFilter.Category -> DispatcharrRepo.channelsByCategory[f.id] ?: emptyList()
        }
    }
    val list = remember(inGroup, narrow) { narrow.apply(inGroup) }

    val entries = buildList {
        add(Triple<LiveFilter, String, Int>(LiveFilter.Favorites, "★ Favorites", Library.favoriteChannels.size))
        add(Triple(LiveFilter.Recent, "Recent", Library.recentChannels.size))
        add(Triple(LiveFilter.Sports, "Sports & Events", 0))
        add(Triple(LiveFilter.All, "All Channels", DispatcharrRepo.channels.size))
        if (!Profiles.kidsMode) add(Triple(LiveFilter.YouTube, "YouTube", Library.youtube.size))
        DispatcharrRepo.liveCategories.filter { !Library.isHidden("live:${it.id}") }.forEach {
            add(Triple(LiveFilter.Category(it.id), it.name, DispatcharrRepo.channelsByCategory[it.id]?.size ?: 0))
        }
    }

    // Typing a channel number on the remote tunes to it (same as in the player).
    LaunchedEffect(numberEntry) {
        if (numberEntry.isEmpty()) return@LaunchedEffect
        delay(1500)
        val n = numberEntry.toIntOrNull()
        numberEntry = ""
        val ch = n?.let { num -> DispatcharrRepo.channels.firstOrNull { it.number == num } }
        if (ch != null) Player.playChannel(context, ch, DispatcharrRepo.channels)
    }

    if (tv) {
        LiveTv(
            entries = entries, filter = filter, onFilter = { filter = it }, list = list, narrow = narrow, onNarrow = { narrow = it }, onNarrowing = { narrowing = true },
            numberEntry = numberEntry, onDigit = { d -> numberEntry = (numberEntry + d).take(5) },
            onSchedule = { programmeFor = it },
        )
    } else {
        val filters: @Composable (Boolean) -> Unit = { vertical ->
            if (vertical) {
                LazyColumn(Modifier.width(260.dp).fillMaxHeight(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item(key = "narrow") { SfListRow(tr("Filter"), { narrowing = true }, detail = narrow.summary ?: tr("Country, quality…"), selected = narrow.summary != null) }
                    items(entries) { (f, name, count) ->
                        Row(Modifier.fillMaxWidth().card({ filter = f }, shape = RoundedCornerShape(10.dp))
                            .background(if (filter == f) Palette.surfaceHigh else Palette.background).padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Text(name, Modifier.weight(1f), fontWeight = if (filter == f) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (count > 0) Text("$count", fontSize = 12.sp, color = Palette.secondary)
                        }
                    }
                }
            } else {
                // Opens on the chosen group: with favorites, recents and sports in front, it can be off screen.
                val row = rememberLazyListState(initialFirstVisibleItemIndex = (entries.indexOfFirst { it.first == filter } - 1).coerceAtLeast(0))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Beside the groups, not among them: they scroll.
                    Box(Modifier.padding(start = Dims.gutter()).size(width = 48.dp, height = 40.dp).card({ narrowing = true }, shape = RoundedCornerShape(24.dp))
                        .background(if (narrow.summary != null) Palette.gradient else SolidColor(Palette.surface)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.FilterList, tr("Filter"), modifier = Modifier.size(22.dp))
                    }
                    LazyRow(state = row, contentPadding = PaddingValues(start = 8.dp, end = Dims.gutter(), top = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries) { (f, name, _) -> Chip(name, filter == f) { filter = f } }
                    }
                }
                narrow.summary?.let { summary ->
                    Row(Modifier.fillMaxWidth().padding(start = Dims.gutter(), end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f)) {
                            Text(summary, Modifier.weight(1f, fill = false), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(channelCount(list.size), Modifier.padding(start = 10.dp), fontSize = 14.sp, color = Palette.secondary, maxLines = 1)
                        }
                        TextButton(onClick = { narrow = narrow.copy(picks = emptyMap()) }) { Text(tr("Clear")) }
                    }
                }
            }
        }

        val wide = isWide()
        val header: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(start = Dims.gutter(), end = 12.dp, top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                PageTitle("Live TV", Modifier.weight(1f))
                HeaderAction(Icons.Filled.CalendarMonth, "Guide", showLabel = true) { nav.push(Screen.Guide) }
                Spacer(Modifier.width(8.dp))
                HeaderAction(Icons.Filled.GridView, "Multiview", showLabel = wide) { MultiviewActivity.open(context) }
                if (DispatcharrRepo.servers.size > 1 && wide) { Spacer(Modifier.width(8.dp)); SourceButton() }
                if (canRecordOnServer() || LiveRecorder.recordings.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    HeaderAction(Icons.Filled.FiberManualRecord, "Recordings", showLabel = wide) { nav.push(Screen.Recordings) }
                }
            }
            SearchField(narrow.query, { narrow = narrow.copy(query = it) }, "Filter channels", Modifier.padding(horizontal = Dims.gutter()))
        }

        val channelList: @Composable () -> Unit = {
            if (filter == LiveFilter.YouTube && !Profiles.kidsMode) {
                YouTubeChannels()
            } else if (list.isEmpty() && narrow.active) {
                EmptyState("Nothing here", "No channels match.", "Clear filters", Icons.Filled.LiveTv) { narrow = ChannelFilter() }
            } else if (list.isEmpty()) {
                EmptyState(if (filter == LiveFilter.Favorites) "No favorites yet" else "Nothing here",
                    if (filter == LiveFilter.Favorites) "Tap the clock next to a channel, then Add to favorites." else "No channels match.", icon = if (filter == LiveFilter.Favorites) Icons.Filled.Star else Icons.Filled.LiveTv)
            } else {
                PullRefresh({ DispatcharrRepo.refreshAll(true) }) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Dims.gutter(), end = Dims.gutter(), top = 2.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(list, key = { it.id }) { ch -> ChannelRow(ch, list) { programmeFor = ch } }
                    }
                }
            }
        }

        if (isWide()) {
            Row(Modifier.fillMaxSize()) {
                filters(true)
                Column(Modifier.weight(1f)) { header(); channelList() }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                header()
                if (DispatcharrRepo.servers.size > 1) Row(Modifier.padding(horizontal = 12.dp)) { SourceButton() }
                filters(false)
                channelList()
            }
        }
    }

    programmeFor?.let { ch -> ProgrammeDialog(ch) { programmeFor = null } }
    if (narrowing) ChannelFilterDialog(narrow, inGroup, { narrow = it }) { narrowing = false }
}

/** No server and no playlist: YouTube needs neither. */
@Composable
private fun WithoutServer() {
    var adding by remember { mutableStateOf(false) }
    val youtube = !Profiles.kidsMode
    if (youtube && Library.youtube.isNotEmpty()) {
        Column(Modifier.fillMaxSize().padding(top = if (isTv()) Dims.overscanY else 12.dp, start = if (isTv()) Dims.gutter() else 0.dp)) {
            PageTitle("Live TV", Modifier.padding(start = if (isTv()) 0.dp else Dims.gutter(), bottom = 12.dp))
            YouTubeChannels()
        }
        return
    }
    EmptyState("No channels yet", "Sign in to your Dispatcharr server in Settings, or add a playlist on your StreamForge Sync server, to watch live channels with the full TV guide.",
        if (youtube) "Follow a YouTube channel" else null, Icons.Filled.LiveTv, if (youtube) ({ adding = true }) else null)
    if (adding) FollowDialog { adding = false }
}

/** Which server or playlist (by its label) the channels come from. Only shown when there is a choice. */
@Composable
private fun SourceButton() {
    val servers = DispatcharrRepo.servers
    val active = DispatcharrRepo.active ?: return
    if (servers.size < 2) return
    var open by remember { mutableStateOf(false) }
    val all = LiveMix.on
    val label = if (all) "All sources" else active.name
    if (isTv()) SfButton(label, { open = true }, icon = Icons.Filled.LiveTv)
    else HeaderAction(Icons.Filled.LiveTv, label, showLabel = true) { open = true }
    if (!open) return
    val first = remember { FocusRequester() }
    SfDialog("Watch channels from", { open = false }) {
        LazyColumn {
            item(key = "all") {
                SfListRow("All sources together", { open = false; LiveMix.choose(true) }, detail = "Films and series stay those of ${active.name}",
                    selected = all, focusRequester = if (all) first else null)
            }
            items(servers, key = { it.id }) { server ->
                val current = !all && server.id == active.id
                SfListRow(server.name, { open = false; LiveMix.choose(false); if (server.id != active.id) DispatcharrRepo.activate(server.id) },
                    selected = current, focusRequester = if (current) first else null)
            }
        }
        InitialFocus(first, always = true)
    }
}

// MARK: TV

@Composable
private fun LiveTv(
    entries: List<Triple<LiveFilter, String, Int>>,
    filter: LiveFilter,
    onFilter: (LiveFilter) -> Unit,
    list: List<Channel>,
    narrow: ChannelFilter,
    onNarrow: (ChannelFilter) -> Unit,
    onNarrowing: () -> Unit,
    numberEntry: String,
    onDigit: (Int) -> Unit,
    onSchedule: (Channel) -> Unit,
) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val focus = remember { LiveFocus() }
    val firstChannel = remember { FocusRequester() }
    InitialFocus(firstChannel, key = list.isNotEmpty())

    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            val code = e.nativeKeyEvent.keyCode
            val digit = when (code) {
                in NativeKeyEvent.KEYCODE_0..NativeKeyEvent.KEYCODE_9 -> code - NativeKeyEvent.KEYCODE_0
                in NativeKeyEvent.KEYCODE_NUMPAD_0..NativeKeyEvent.KEYCODE_NUMPAD_9 -> code - NativeKeyEvent.KEYCODE_NUMPAD_0
                else -> -1
            }
            if (digit < 0) {
                false
            } else {
                if (e.type == KeyEventType.KeyDown) onDigit(digit)
                true
            }
        },
    ) {
        Column(Modifier.fillMaxSize().padding(top = Dims.overscanY)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter()).height(66.dp.withText()), verticalAlignment = Alignment.CenterVertically) {
                PageTitle("Live TV", Modifier.weight(1f))
                SfTextField(narrow.query, { onNarrow(narrow.copy(query = it)) }, "Filter channels", Modifier.width(300.dp), icon = Icons.Filled.Search)
                Spacer(Modifier.width(14.dp))
                if (DispatcharrRepo.servers.size > 1) { SourceButton(); Spacer(Modifier.width(14.dp)) }
                SfButton("Guide", { nav.push(Screen.Guide) }, icon = Icons.Filled.CalendarMonth)
                Spacer(Modifier.width(14.dp))
                SfButton(null, { MultiviewActivity.open(context) }, icon = Icons.Filled.GridView, contentDescription = "Multiview")
                if (canRecordOnServer() || LiveRecorder.recordings.isNotEmpty()) {
                    Spacer(Modifier.width(14.dp))
                    SfButton("Recordings", { nav.push(Screen.Recordings) }, icon = Icons.Filled.FiberManualRecord)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.weight(1f).fillMaxWidth()) {
                // Categories
                LazyColumn(
                    Modifier.width(250.dp).fillMaxHeight(),
                    contentPadding = PaddingValues(start = Dims.gutter() - 12.dp, end = 8.dp, bottom = Dims.overscanY),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item(key = "narrow") { SfListRow(tr("Filter"), onNarrowing, detail = narrow.summary ?: tr("Country, quality…"), selected = narrow.summary != null) }
                    items(entries, key = { it.second + it.first.toString() }) { (f, name, count) ->
                        SfListRow(name, { onFilter(f) }, selected = filter == f, trailing = if (count > 0) "$count" else null)
                    }
                }
                // Channels
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (filter == LiveFilter.YouTube && !Profiles.kidsMode) {
                        YouTubeChannels()
                    } else if (list.isEmpty() && narrow.active) {
                        EmptyState("Nothing here", "No channels match.", "Clear filters") { onNarrow(ChannelFilter()) }
                    } else if (list.isEmpty()) {
                        EmptyState(if (filter == LiveFilter.Favorites) "No favorites yet" else "Nothing here",
                            if (filter == LiveFilter.Favorites) "Open a channel's schedule and choose Add to favorites." else "No channels match.")
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 10.dp, end = 14.dp, top = 6.dp, bottom = Dims.overscanY + 40.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(list, key = { _, ch -> ch.id }) { index, ch ->
                                TvChannelRow(ch, list, if (index == 0) firstChannel else null, onFocused = { focus.channel = ch }) { onSchedule(ch) }
                            }
                        }
                    }
                }
                if (filter != LiveFilter.YouTube) ChannelPreview(focus, onSchedule, Modifier.width(300.dp).fillMaxHeight().padding(end = Dims.gutter(), bottom = Dims.overscanY))
            }
        }
        if (numberEntry.isNotEmpty()) {
            Text(numberEntry, fontSize = 56.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 60.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Palette.raised).padding(horizontal = 26.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun TvChannelRow(ch: Channel, list: List<Channel>, requester: FocusRequester?, onFocused: () -> Unit, onSchedule: () -> Unit) {
    val context = LocalContext.current
    val now = GuideRepo.now(ch)
    val sports = now?.let { GuideRepo.isEvent(it) } == true
    LaunchedEffect(ch.id) { GuideRepo.ensure(ch) }
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().height(94.dp.withText())
            .card({ Player.playChannel(context, ch, list) }, onSchedule, shape, focusScale = 1.02f, glow = false,
                focusKey = "ch/${ch.id}", focusRequester = requester, onFocus = { if (it) onFocused() })
            .background(Palette.surface).hairline(shape),
    ) {
        Row(Modifier.weight(1f).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            ChannelLogo(ch.icon, ch.name, 62.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val number = if (Settings.values.showChannelNumbers && ch.number != null) "${ch.number}  " else ""
                    Text(number + ch.name, fontSize = 15.sp, color = Palette.secondary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    if (Library.isFavoriteChannel(ch.id)) { Spacer(Modifier.width(8.dp)); Icon(Icons.Filled.Star, null, tint = Palette.gold, modifier = Modifier.size(16.dp)) }
                    if (ch.hasArchive) { Spacer(Modifier.width(8.dp)); Icon(Icons.Filled.History, null, tint = Palette.secondary, modifier = Modifier.size(16.dp)) }
                    if (sports) { Spacer(Modifier.width(8.dp)); Pill("EVENT", Palette.live) }
                }
                Text(now?.title ?: tr("No programme information"), fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (now != null) Color.White else Palette.secondary)
                now?.let { Text(minutesLeft(it), fontSize = 14.sp, color = Palette.secondary, maxLines = 1) }
            }
        }
        AiringLine(now)
    }
}

/** Right-hand panel: what's on the focused channel now and next, with watch / schedule / favorite. */
@Composable
private fun ChannelPreview(focus: LiveFocus, onSchedule: (Channel) -> Unit, modifier: Modifier) {
    val ch = focus.channel
    Column(modifier.padding(start = 12.dp)) {
        if (ch != null) ChannelPreviewBody(ch, onSchedule)
    }
}

@Composable
private fun ChannelPreviewBody(ch: Channel, onSchedule: (Channel) -> Unit) {
    val context = LocalContext.current
    run {
        val now = GuideRepo.now(ch)
        val next = GuideRepo.next(ch)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.surface).padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelLogo(ch.icon, ch.name, 52.dp)
                Spacer(Modifier.width(12.dp))
                Text(ch.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(16.dp))
            if (now != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LiveBadge()
                    Spacer(Modifier.width(8.dp))
                    Text("${timeText(now.start)} – ${timeText(now.end)}", fontSize = 14.sp, color = Palette.secondary)
                }
                Spacer(Modifier.height(6.dp))
                Text(now.title, style = display(22.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                now.desc?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = Palette.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                ProgressLine(now.progress, height = 4.dp)
            } else {
                Text(tr("No programme information"), fontSize = 16.sp, color = Palette.secondary)
            }
            next?.let {
                Spacer(Modifier.height(16.dp))
                Text("Next at ${timeText(it.start)}", fontSize = 14.sp, color = Palette.secondary)
                Text(it.title, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SfButton(null, { Player.playChannel(context, ch, DispatcharrRepo.channels) }, icon = Icons.Filled.PlayArrow, kind = ButtonKind.PRIMARY, contentDescription = "Watch")
            SfButton(null, { onSchedule(ch) }, icon = Icons.Filled.Schedule, contentDescription = "Schedule")
            SfButton(null, { Library.toggleFavoriteChannel(ch.id) }, icon = if (Library.isFavoriteChannel(ch.id)) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = if (Library.isFavoriteChannel(ch.id)) "Remove favorite" else "Add to favorites")
        }
        Spacer(Modifier.height(12.dp))
        // Long-press isn't discoverable on a remote: say so.
        Text("Tip: hold OK on a channel for its schedule, catch-up and recording.", fontSize = 14.sp, lineHeight = 19.sp, color = Palette.tertiary)
    }
}

// MARK: Phone rows

/** 48 dp header action: icon only on phones, icon + label when there's room. */
@Composable
private fun HeaderAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, showLabel: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.height(48.dp).then(if (showLabel) Modifier else Modifier.width(48.dp))
            .card(onClick, shape = RoundedCornerShape(24.dp)).background(Palette.surfaceHigh)
            .padding(horizontal = if (showLabel) 14.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, tr(label), modifier = Modifier.size(22.dp))
        if (showLabel) { Spacer(Modifier.width(6.dp)); Text(tr(label), fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
fun ChannelRow(ch: Channel, list: List<Channel>, onLongClick: () -> Unit) {
    val context = LocalContext.current
    val now = GuideRepo.now(ch)
    val next = GuideRepo.next(ch)
    val sports = now?.let { GuideRepo.isEvent(it) } == true
    LaunchedEffect(ch.id) { GuideRepo.ensure(ch) }
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().card({ Player.playChannel(context, ch, list) }, onLongClick, shape).background(Palette.surface).hairline(shape)) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ChannelLogo(ch.icon, ch.name, 54.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val number = if (Settings.values.showChannelNumbers && ch.number != null) "${ch.number}  " else ""
                    Text(number + ch.name, fontSize = 13.sp, color = Palette.secondary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    if (Library.isFavoriteChannel(ch.id)) { Spacer(Modifier.width(6.dp)); Icon(Icons.Filled.Star, null, tint = Palette.gold, modifier = Modifier.size(14.dp)) }
                    if (ch.hasArchive) { Spacer(Modifier.width(6.dp)); Icon(Icons.Filled.History, null, tint = Palette.secondary, modifier = Modifier.size(14.dp)) }
                    if (sports) { Spacer(Modifier.width(6.dp)); Pill("EVENT", Palette.live) }
                }
                Text(now?.title ?: tr("No programme information"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (now != null) Color.White else Palette.secondary)
                val more = listOfNotNull(now?.let { minutesLeft(it) }, next?.let { tr("Next: %s", it.title) })
                if (more.isNotEmpty()) Text(more.joinToString("  ·  "), fontSize = 13.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // The schedule, catch-up, recording and favorites were only behind a long press.
            IconButton(onClick = onLongClick) {
                Icon(Icons.Filled.Schedule, tr("Schedule"), tint = Palette.secondary, modifier = Modifier.size(22.dp))
            }
        }
        AiringLine(now)
    }
}

/** "24 min left". */
fun minutesLeft(p: Programme): String {
    val m = ((p.end - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1)
    return if (m >= 90) tr("Until %s", timeText(p.end)) else tr("%s min left", m)
}

/** How far the programme is, along the whole lower edge of its card. */
@Composable
fun AiringLine(now: Programme?) {
    Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.08f))) {
        if (now != null) Box(Modifier.fillMaxWidth(now.progress.coerceIn(0f, 1f)).height(3.dp).background(Palette.accent))
    }
}

// MARK: Schedule

private fun canRecordOnServer() = DispatcharrRepo.restClient() != null || ServerSync.signedIn
private fun canRecordOnServer(ch: Channel) = DispatcharrRepo.restClient(ch.id) != null || ServerSync.signedIn

/** Dispatcharr records when it can; playlists and XC-only sign-ins are recorded by the sync server. */
private suspend fun scheduleRecording(ch: Channel, p: Programme) {
    val rest = DispatcharrRepo.restClient(ch.id)
    if (rest != null) { rest.scheduleRecording(LiveMix.real(ch.id), p); return }
    ServerExtras.record(sourceOf(ch), ch, p)
}

private fun sourceOf(ch: Channel) = LiveMix.server(ch.id)?.id ?: throw java.io.IOException("This channel's source is gone")

/** Full schedule for one channel: watch, catch-up, record, favorite. */
@Composable
fun ProgrammeDialog(ch: Channel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tv = isTv()
    var message by remember { mutableStateOf<String?>(null) }
    // Asked for the first time somebody sets a reminder; without it reminders show inside the app only.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) message = "Notifications are off: reminders only show while StreamForge is open."
    }
    val remind: (Programme) -> Unit = { p ->
        Reminders.toggle(context, ch, p)
        message = if (Reminders.has(ch.id, p)) "We'll remind you when “${p.title}” starts" else "Reminder removed"
        if (!tv && Build.VERSION.SDK_INT >= 33 && !Reminders.canNotify(context)) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    // TV: future programmes offer more than one action, so choosing one asks which.
    var choosing by remember { mutableStateOf<Programme?>(null) }
    LaunchedEffect(ch.id) { GuideRepo.ensure(ch) }
    val programmes = GuideRepo.forChannel(ch).filter { it.end > System.currentTimeMillis() - (ch.archiveDays.coerceAtLeast(1)) * 86_400_000L }
    val liveIndex = programmes.indexOfFirst { it.isLive }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = liveIndex)
    val first = remember { FocusRequester() }
    val favorite = Library.isFavoriteChannel(ch.id)
    val watch = { onDismiss(); Player.playChannel(context, ch, emptyList()) }
    val record: (Programme) -> Unit = { p ->
        scope.launch {
            message = runCatching { scheduleRecording(ch, p); "Scheduled “${p.title}”" }
                .getOrElse { it.message ?: "Couldn't schedule" }
        }
    }
    // Kept by the sync server, whichever source the channel is on.
    val recordSeries: (Programme) -> Unit = { p ->
        scope.launch {
            message = runCatching { ServerExtras.recordSeries(sourceOf(ch), ch, p) }.fold(
                { "Recording every “${p.title}” on ${ch.name}" + if (it.planned > 0) " · ${it.planned} planned" else "" },
                { it.message ?: "Couldn't set up the series" })
        }
    }
    SfDialog(
        ch.name, onDismiss,
        subtitle = (if (tv) message else null) ?: GuideRepo.now(ch)?.let { "Now: ${it.title}" },
        actions = {
            if (tv) {
                SfButton("Watch", watch, icon = Icons.Filled.PlayArrow, kind = ButtonKind.PRIMARY)
                SfButton(if (favorite) "Remove favorite" else "Add to favorites", { Library.toggleFavoriteChannel(ch.id) },
                    icon = if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder)
            } else {
                TextButton(onClick = { Library.toggleFavoriteChannel(ch.id) }) { Text(if (favorite) "Remove favorite" else "Add to favorites") }
            }
        },
    ) {
        if (!tv) message?.let { Text(it, color = Palette.accent) }
        LazyColumn(if (tv) Modifier.fillMaxSize() else Modifier.height(420.dp), state = listState, verticalArrangement = Arrangement.spacedBy(if (tv) 4.dp else 0.dp)) {
            if (programmes.isEmpty()) item { Text(tr("No guide data for this channel."), color = Palette.secondary, fontSize = if (tv) 18.sp else 14.sp) }
            itemsIndexed(programmes) { i, p ->
                val past = p.end < System.currentTimeMillis()
                val canRecord = !past && !p.isLive && canRecordOnServer(ch)
                if (tv) {
                    val action: (() -> Unit)? = when {
                        p.isLive -> watch
                        past && ch.hasArchive -> { { onDismiss(); Player.playCatchup(context, ch, p) } }
                        canRecord -> { { choosing = p } }
                        !past -> { { remind(p) } }
                        else -> null
                    }
                    val label = when {
                        p.isLive -> "Watch"
                        past && ch.hasArchive -> "Catch-up"
                        !past && Reminders.has(ch.id, p) -> "Reminder set"
                        canRecord -> "Remind or record"
                        !past -> "Remind me"
                        else -> null
                    }
                    SfListRow(
                        title = "${timeText(p.start)}   ${p.title}",
                        onClick = { action?.invoke() },
                        detail = p.desc,
                        selected = p.isLive,
                        trailing = label,
                        focusRequester = if (i == liveIndex) first else null,
                    )
                } else {
                    ProgrammeRow(ch, p, onWatch = watch, onCatchup = { onDismiss(); Player.playCatchup(context, ch, p) },
                        onRecord = { record(p) }, onRemind = { remind(p) }, onRecordSeries = { recordSeries(p) })
                }
            }
        }
        if (tv && programmes.isNotEmpty()) InitialFocus(first, always = true)
    }
    choosing?.let { p ->
        val top = remember { FocusRequester() }
        SfDialog(p.title, { choosing = null }, subtitle = "${ch.name} · ${timeText(p.start)}") {
            SfListRow(if (Reminders.has(ch.id, p)) "Remove reminder" else "Remind me", { choosing = null; remind(p) }, focusRequester = top)
            SfListRow(tr("Record"), { choosing = null; record(p) })
            if (ServerSync.signedIn) SfListRow(tr("Record series"), { choosing = null; recordSeries(p) }, detail = tr("This and every new one on %s", ch.name))
            InitialFocus(top, always = true)
        }
    }
}

@Composable
private fun ProgrammeRow(ch: Channel, p: Programme, onWatch: () -> Unit, onCatchup: () -> Unit, onRecord: () -> Unit, onRemind: () -> Unit, onRecordSeries: () -> Unit) {
    val past = p.end < System.currentTimeMillis()
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(timeText(p.start), fontWeight = FontWeight.SemiBold, modifier = Modifier.width(64.dp))
            Text(p.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), color = if (past) Palette.secondary else Color.White)
            if (p.isLive) LiveBadge()
        }
        p.desc?.let { Text(it, fontSize = 12.sp, color = Palette.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (p.isLive) TextButton(onClick = onWatch) { Text(tr("Watch")) }
            if (past && ch.hasArchive) TextButton(onClick = onCatchup) { Text(tr("Catch-up")) }
            if (!past && !p.isLive && canRecordOnServer(ch)) TextButton(onClick = onRecord) { Text(tr("Record")) }
            if (p.start > System.currentTimeMillis()) TextButton(onClick = onRemind) { Text(if (Reminders.has(ch.id, p)) "Remove reminder" else "Remind me") }
            if (!past && ServerSync.signedIn) TextButton(onClick = onRecordSeries) { Text(tr("Record series")) }
        }
    }
}
