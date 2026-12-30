package com.mohamedt.streamforge.ui.screens

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Brush
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isWide
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import com.mohamedt.streamforge.core.tr
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.remote.RemotePhone
import com.mohamedt.streamforge.remote.RemoteTv
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.dispatcharr.Airing
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.GuideRepo
import com.mohamedt.streamforge.metadata.Tmdb
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.stremio.Addons
import com.mohamedt.streamforge.library.forProfile
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.KeylineScroll
import com.mohamedt.streamforge.ui.LocalNav
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.PosterCard
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.SfTextField
import com.mohamedt.streamforge.ui.Shelf
import com.mohamedt.streamforge.ui.TvRowCardOffset
import com.mohamedt.streamforge.ui.VoiceButton
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.isTv
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The last search and what it found, so coming back from a result doesn't search again; and past searches. */
private object SearchMemory {
    var key: Any? = null
    var channels: List<Channel> = emptyList()
    var airings: List<Airing> = emptyList()
    var groups: List<Pair<String, List<MediaItem>>> = emptyList()
    fun key(query: String) = Triple(query.trim(), Profiles.activeId, DispatcharrRepo.movieItems.size)

    private fun pref() = "search.recent.${Profiles.activeId}"
    fun recent(): List<String> = Store.prefs.getString(pref(), null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
    fun remember(query: String) {
        val q = query.trim().replace('\n', ' ')
        if (q.length < 2) return
        Store.prefs.edit().putString(pref(), (listOf(q) + recent().filter { !it.equals(q, ignoreCase = true) }).take(8).joinToString("\n")).apply()
    }
    fun forget() = Store.prefs.edit().remove(pref()).apply()
}

@Composable
fun SearchScreen() {
    val nav = LocalNav.current
    val context = LocalContext.current
    val tv = isTv()
    var query by rememberSaveable { mutableStateOf("") }
    val known = remember { SearchMemory.key == SearchMemory.key(query) }
    var channels by remember { mutableStateOf(if (known) SearchMemory.channels else emptyList()) }
    var airings by remember { mutableStateOf(if (known) SearchMemory.airings else emptyList()) }
    var schedule by remember { mutableStateOf<Channel?>(null) }
    var groups by remember { mutableStateOf(if (known) SearchMemory.groups else emptyList()) }
    var recent by remember { mutableStateOf(SearchMemory.recent()) }
    var searching by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val columns = if (tv || isWide()) 4 else 2

    // Typed on the phone that controls this TV; or for the TV this phone controls.
    LaunchedEffect(RemoteTv.search) { RemoteTv.search?.let { query = it; RemoteTv.search = null } }
    LaunchedEffect(query) { RemotePhone.query = query }
    LaunchedEffect(query) {
        val q = query.trim()
        // Reset the spinner too: a cancelled previous search leaves `searching` true.
        if (q.length < 2) { channels = emptyList(); airings = emptyList(); groups = emptyList(); searching = false; return@LaunchedEffect }
        if (SearchMemory.key == SearchMemory.key(q)) { channels = SearchMemory.channels; airings = SearchMemory.airings; groups = SearchMemory.groups; searching = false; return@LaunchedEffect }
        delay(350)
        searching = true
        val serverName = DispatcharrRepo.active?.name ?: "your server"
        val allChannels = DispatcharrRepo.channels
        val allMovies = DispatcharrRepo.movieItems
        val allSeries = DispatcharrRepo.seriesItems
        // Walks the whole library: off the main thread, stopping at the first 30 / 40 hits. A newer
        // query cancels this effect (the result is then dropped).
        val (foundChannels, local) = withContext(Dispatchers.Default) {
            val ch = allChannels.asSequence().filter { it.name.contains(q, ignoreCase = true) }.take(30).toList()
            ch to buildList {
                allMovies.asSequence().filter { it.title.contains(q, ignoreCase = true) }.take(40).toList()
                    .takeIf { it.isNotEmpty() }?.let { add("Movies on $serverName" to it) }
                allSeries.asSequence().filter { it.title.contains(q, ignoreCase = true) }.take(40).toList()
                    .takeIf { it.isNotEmpty() }?.let { add("Series on $serverName" to it) }
            }
        }
        channels = foundChannels
        groups = local
        airings = GuideRepo.search(q, allChannels, 20)
        if (Tmdb.configured) runCatching { Tmdb.search(q) }.getOrNull()?.forProfile()?.takeIf { it.isNotEmpty() }?.let { groups = groups + ("TMDB" to it) }
        for ((entry, metas) in runCatching { Addons.search(q) }.getOrDefault(emptyList())) {
            val found = metas.take(40).map { it.toItem(entry.addon.id) }.forProfile()
            if (found.isNotEmpty()) groups = groups + ("${entry.title} · ${entry.addon.name}" to found)
        }
        searching = false
        SearchMemory.channels = channels
        SearchMemory.airings = airings
        SearchMemory.groups = groups
        SearchMemory.key = SearchMemory.key(q)
    }
    // A search counts as one to remember once something it found was opened.
    val opened = { SearchMemory.remember(query); recent = SearchMemory.recent() }
    if (!known) InitialFocus(fieldFocus)
    schedule?.let { ch -> ProgrammeDialog(ch) { schedule = null } }

    Column(Modifier.fillMaxSize().padding(top = if (tv) Dims.overscanY else 0.dp)) {
        if (tv) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter()), verticalAlignment = Alignment.CenterVertically) {
                PageTitle("Search", Modifier.padding(end = 28.dp))
                SfTextField(query, { query = it }, "Movies, series, channels, programmes — press OK to type or speak", Modifier.weight(1f, fill = false).widthIn(max = 680.dp),
                    icon = Icons.Filled.Search, imeAction = ImeAction.Search, focusRequester = fieldFocus)
                Spacer(Modifier.width(14.dp))
                VoiceButton { query = it }
            }
            Spacer(Modifier.height(10.dp))
        } else {
            PageTitle("Search", Modifier.padding(start = Dims.gutter(), top = 14.dp, bottom = 10.dp))
            SfTextField(query, { query = it }, tr("Movies, series, channels, programmes"), Modifier.padding(horizontal = Dims.gutter()).padding(bottom = 8.dp), icon = Icons.Filled.Search,
                imeAction = ImeAction.Search, focusRequester = fieldFocus)
        }
        KeylineScroll(TvRowCardOffset, enabled = tv) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = if (tv) 120.dp else 16.dp)) {
                item(key = "channels") {
                    Shelf("Live channels", channels, key = { it.id }, rowKey = "channels") { ch ->
                        ChannelTile(ch, GuideRepo.now(ch)) { opened(); Player.playChannel(context, ch, channels) }
                    }
                }
                if (airings.isNotEmpty()) {
                    item(key = "guide") {
                        Text("In the TV guide", fontSize = if (tv) 22.sp else 18.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = Dims.gutter(), vertical = 10.dp))
                    }
                    items(airings.size, key = { "a-${airings[it].channel.id}-${airings[it].programme.start}-$it" }) { i ->
                        val a = airings[i]
                        val live = a.programme.isLive
                        SfListRow(a.programme.title,
                            { opened(); if (live) Player.playChannel(context, a.channel, airings.filter { it.programme.isLive }.map { it.channel }.distinct()) else schedule = a.channel },
                            Modifier.padding(horizontal = Dims.gutter() - (if (tv) 18.dp else 10.dp), vertical = 2.dp).widthIn(max = 760.dp),
                            detail = a.channel.name + " · " + if (live) "On now" else airTime(a.programme.start), trailing = if (live) "Watch" else null)
                    }
                }
                groups.forEachIndexed { i, (title, items) ->
                    // Two catalogs can share a display title: key by position to avoid duplicate-key crashes.
                    item(key = "g$i") { Shelf(title, items, key = { it.id }, rowKey = "g$i") { PosterCard(it, { opened(); nav.push(Screen.Detail(it)) }) } }
                }
                if (searching) item(key = "spinner") { CircularProgressIndicator(Modifier.padding(horizontal = Dims.gutter(), vertical = 24.dp), color = Color.White) }
                if (!searching && query.trim().length >= 2 && channels.isEmpty() && airings.isEmpty() && groups.isEmpty()) item(key = "none") {
                    Text("Nothing found for “${query.trim()}”. Try another title or check the spelling.", color = Palette.secondary,
                        fontSize = if (tv) 18.sp else 14.sp, modifier = Modifier.padding(horizontal = Dims.gutter(), vertical = 16.dp))
                }
                if (query.trim().length < 2 && recent.isNotEmpty()) item(key = "recent") {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Dims.gutter(), vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (tv) 12.dp else 8.dp)) {
                        recent.forEach { r -> Chip(r, false) { query = r } }
                        Chip("Clear", false) { SearchMemory.forget(); recent = emptyList() }
                    }
                }
                if (query.trim().length < 2) {
                    item(key = "explore") {
                        Text(tr("Explore addon catalogs"), style = display(if (tv) 20.sp else 19.sp),
                            modifier = Modifier.padding(horizontal = Dims.gutter(), vertical = if (tv) 12.dp else 14.dp))
                    }
                    itemsIndexed(Addons.catalogs.chunked(columns), key = { i, _ -> "c-$i" }) { i, row ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter(), vertical = if (tv) 8.dp else 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(if (tv) 16.dp else 10.dp)) {
                            row.forEachIndexed { j, entry -> CatalogTile(entry, i * columns + j, Modifier.weight(1f)) { nav.push(Screen.Catalog(entry)) } }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

private val tileColors = listOf(0xFF6C3FD1, 0xFFB5394B, 0xFF1D6FA8, 0xFF1C7F5F, 0xFFB0641B, 0xFFA33A7C).map { Color(it) }

/** A catalog as a coloured tile, its kind drawn large in the corner. */
@Composable
private fun CatalogTile(entry: Addons.CatalogEntry, index: Int, modifier: Modifier, onClick: () -> Unit) {
    val tv = isTv()
    val shape = RoundedCornerShape(16.dp)
    val color = tileColors[index % tileColors.size]
    Box(modifier.height(if (tv) 112.dp else 96.dp).card(onClick, shape = shape, focusKey = "catalog/$index")
        .background(Brush.linearGradient(listOf(color, color.copy(red = color.red * 0.55f, green = color.green * 0.55f, blue = color.blue * 0.55f)))).hairline(shape)) {
        Icon(if (entry.catalog.type == "series") Icons.Filled.Tv else Icons.Filled.Movie, null, tint = Color.White.copy(alpha = 0.16f),
            modifier = Modifier.align(Alignment.BottomEnd).offset(x = 14.dp, y = 16.dp).size(86.dp))
        Column(Modifier.padding(14.dp)) {
            Text(entry.title, fontSize = if (tv) 17.sp else 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(entry.addon.name, fontSize = if (tv) 14.sp else 12.sp, color = Color.White.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun airTime(ms: Long): String = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(ms)) + ", " + timeText(ms)
