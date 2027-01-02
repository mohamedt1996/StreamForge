package com.mohamedt.streamforge.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.radio.RadioDirectory
import com.mohamedt.streamforge.radio.RadioGroup
import com.mohamedt.streamforge.radio.RadioKind
import com.mohamedt.streamforge.radio.RadioPlayer
import com.mohamedt.streamforge.radio.RadioQuery
import com.mohamedt.streamforge.radio.RadioStation
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.EmptyState
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.LeftToRight
import com.mohamedt.streamforge.ui.LocalShelfKey
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.RemotePage
import com.mohamedt.streamforge.ui.SearchField
import com.mohamedt.streamforge.ui.SfButton
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.SfTextField
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isTv
import com.mohamedt.streamforge.ui.withText
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the directory answers to the chosen country, language, genre or name, page by page. */
private class RadioSearch {
    var stations by mutableStateOf<List<RadioStation>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var failure by mutableStateOf<String?>(null); private set
    private var query: RadioQuery? = null
    /** An answer came, if only an empty one. */
    var hasAsked by mutableStateOf(false); private set
    private var offset = 0
    private var complete = false

    suspend fun load(new: RadioQuery, again: Boolean = false) {
        if (!again && new == query && failure == null) return
        query = new
        stations = emptyList()
        offset = 0
        complete = false
        hasAsked = false
        more()
    }

    suspend fun more() {
        val q = query ?: return
        if (complete) return
        loading = true
        failure = null
        try {
            val found = RadioDirectory.search(q, offset)
            if (query != q) return
            stations = (stations + found).distinctBy { it.id }
            offset += RadioDirectory.PAGE
            hasAsked = true
            complete = found.size < RadioDirectory.PAGE / 2 // some of a page are left out as doubles
        } catch (e: CancellationException) {
            // Left before the answer came: the next visit asks again.
            if (query == q) query = null
            throw e
        } catch (e: Exception) {
            if (query == q) failure = e.message
        } finally {
            if (query == q || query == null) loading = false
        }
    }
}

private enum class RadioSource(val title: String) { FAVORITES("Favorites"), RECENT("Recent"), PLAYLISTS("My playlists"), WORLD("All stations") }

private const val COUNTRY = "radio.country"

@Composable
fun RadioScreen() {
    val tv = isTv()
    val scope = rememberCoroutineScope()
    var picked by rememberSaveable { mutableStateOf<RadioSource?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    // Starts with the country the device is set to; empty: all of them.
    var country by remember { mutableStateOf(Store.prefs.getString(COUNTRY, null) ?: Locale.getDefault().country.takeIf { it.length == 2 }.orEmpty()) }
    var genre by remember { mutableStateOf<RadioGroup?>(null) }
    var language by remember { mutableStateOf<RadioGroup?>(null) }
    var picking by remember { mutableStateOf<RadioKind?>(null) }
    val search = remember { RadioSearch() }
    val first = remember { FocusRequester() }

    val words = name.trim()
    val favorites = Library.favoriteRadio
    val playlists = remember(DispatcharrRepo.channels) { DispatcharrRepo.channels.filter { it.isRadio }.map { RadioStation.of(it) } }
    val source = picked ?: if (favorites.isEmpty()) RadioSource.WORLD else RadioSource.FAVORITES
    val world = source == RadioSource.WORLD || words.isNotEmpty()
    // A name is looked for everywhere, with the chosen country's stations first.
    val query = if (words.isEmpty()) RadioQuery(country = country.ifEmpty { null }, language = language?.id, genre = genre?.id) else RadioQuery(name = words)
    val list: List<RadioStation> = when {
        words.isNotEmpty() -> {
            val own = playlists.filter { it.name.contains(words, ignoreCase = true) }
            own + search.stations.sortedBy { if (it.country == country) 0 else 1 }
        }
        source == RadioSource.FAVORITES -> favorites
        source == RadioSource.RECENT -> Library.recentStations
        source == RadioSource.PLAYLISTS -> playlists
        else -> search.stations
    }

    LaunchedEffect(world, query) {
        if (!world) return@LaunchedEffect
        // Not for every letter.
        if (words.isNotEmpty()) delay(450)
        search.load(query)
    }
    InitialFocus(first)

    Column(Modifier.fillMaxSize()) {
        if (tv) {
            Row(Modifier.fillMaxWidth().padding(start = Dims.gutter(), end = Dims.gutter(), top = Dims.overscanY).height(72.dp.withText()), verticalAlignment = Alignment.CenterVertically) {
                PageTitle("Radio")
                Spacer(Modifier.width(24.dp))
                SfTextField(name, { name = it }, "Search stations", Modifier.width(300.dp), icon = Icons.Filled.Search)
                Spacer(Modifier.width(24.dp))
                RadioPanel(Modifier.weight(1f))
            }
        } else {
            PageTitle("Radio", Modifier.padding(horizontal = Dims.gutter()).padding(bottom = 10.dp))
            SearchField(name, { name = it }, "Search stations", Modifier.padding(horizontal = Dims.gutter()))
        }
        if (words.isEmpty()) {
            val room = PaddingValues(horizontal = Dims.gutter(), vertical = if (tv) 10.dp else 8.dp)
            LazyRow(contentPadding = room, horizontalArrangement = Arrangement.spacedBy(if (tv) 14.dp else 8.dp)) {
                items(RadioSource.entries.filter { it != RadioSource.PLAYLISTS || playlists.isNotEmpty() }) { s ->
                    Chip(s.title, source == s, focusRequester = if (s == source) first else null) { picked = s }
                }
            }
            if (source == RadioSource.WORLD) LazyRow(contentPadding = PaddingValues(start = Dims.gutter(), end = Dims.gutter(), bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(if (tv) 14.dp else 8.dp)) {
                // Once something is chosen, a filter shows that instead of its own name.
                item { Chip((if (country.isEmpty()) tr(RadioKind.COUNTRIES.title) else RadioStation.countryName(country)) + "  ▾", country.isNotEmpty()) { picking = RadioKind.COUNTRIES } }
                item { Chip((genre?.name ?: tr(RadioKind.GENRES.title)) + "  ▾", genre != null) { picking = RadioKind.GENRES } }
                item { Chip((language?.name ?: tr(RadioKind.LANGUAGES.title)) + "  ▾", language != null) { picking = RadioKind.LANGUAGES } }
            }
        } else Spacer(Modifier.height(10.dp))

        val failure = search.failure
        when {
            list.isNotEmpty() -> LazyColumn(Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Dims.gutter(), end = Dims.gutter(), top = 4.dp, bottom = if (tv) Dims.overscanY + 20.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 8.dp)) {
                itemsIndexed(list, key = { _, s -> s.id }) { i, station ->
                    RadioRow(station, list)
                    if (world && i >= list.size - 10) LaunchedEffect(list.size) { if (!search.loading && search.failure == null) scope.launch { search.more() } }
                }
                if (world) item(key = "foot") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                        if (search.loading) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White)
                        else if (failure != null) SfButton("Retry", { scope.launch { search.more() } })
                        else Text(tr("Stations from radio-browser.info, a free public directory."), fontSize = if (tv) 14.sp else 12.sp, color = Palette.secondary, textAlign = TextAlign.Center)
                    }
                }
            }
            world && failure != null -> EmptyState("Couldn't load stations", failure, "Retry", Icons.Filled.Radio) { scope.launch { search.load(query, again = true) } }
            world && !search.loading && search.hasAsked -> EmptyState("No stations found", "Try another name, or fewer filters.", icon = Icons.Filled.Radio)
            world -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
            else -> EmptyState(if (source == RadioSource.FAVORITES) "No favorites yet" else "Nothing here", "Tap the star next to a station to keep it here.", icon = Icons.Filled.Radio)
        }
    }

    picking?.let { kind ->
        val chosen = when (kind) { RadioKind.COUNTRIES -> country.ifEmpty { null }; RadioKind.GENRES -> genre?.id; RadioKind.LANGUAGES -> language?.id }
        RadioPicker(kind, chosen, { picking = null }) { pick ->
            when (kind) {
                RadioKind.COUNTRIES -> { country = pick?.id.orEmpty(); Store.prefs.edit().putString(COUNTRY, country).apply() }
                RadioKind.GENRES -> genre = pick
                RadioKind.LANGUAGES -> language = pick
            }
            picked = RadioSource.WORLD
            picking = null
        }
    }
}

/** One of the directory's countries, languages or genres, those with the most stations first. */
@Composable
private fun RadioPicker(kind: RadioKind, chosen: String?, onDismiss: () -> Unit, onPick: (RadioGroup?) -> Unit) {
    var groups by remember { mutableStateOf<List<RadioGroup>>(emptyList()) }
    var failure by remember { mutableStateOf<String?>(null) }
    var words by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(kind) {
        try { groups = RadioDirectory.list(kind) } catch (e: CancellationException) { throw e } catch (e: Exception) { failure = e.message }
    }
    val shown = remember(groups, words) { groups.filter { words.isBlank() || it.name.contains(words.trim(), ignoreCase = true) || it.id.contains(words.trim(), ignoreCase = true) } }
    SfDialog(tr(kind.title), onDismiss) {
        if (isTv()) SfTextField(words, { words = it }, "Search", Modifier.padding(bottom = 8.dp), icon = Icons.Filled.Search)
        else SearchField(words, { words = it }, "Search", Modifier.padding(bottom = 8.dp))
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            if (words.isBlank()) item(key = "") { SfListRow(tr("All"), { onPick(null) }, selected = chosen == null, focusRequester = first) }
            items(shown, key = { it.id }) { g -> SfListRow(g.name, { onPick(g) }, selected = g.id == chosen, trailing = "${g.count}") }
            if (groups.isEmpty()) item(key = "wait") {
                Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    failure?.let { Text(it, color = Palette.secondary) } ?: CircularProgressIndicator(Modifier.size(28.dp), color = Color.White)
                }
            }
        }
        InitialFocus(first, always = true)
    }
}

/** Plays a station, or pauses it when it is the one that plays. */
private fun press(context: android.content.Context, station: RadioStation, list: List<RadioStation>) {
    if (RadioPlayer.station?.id == station.id) RadioPlayer.toggle() else RadioPlayer.play(context, station, list)
}

@Composable
private fun RadioRow(station: RadioStation, list: List<RadioStation>) {
    val context = LocalContext.current
    val tv = isTv()
    val on = RadioPlayer.station?.id == station.id
    val favorite = Library.isFavorite(station)
    val shape = RoundedCornerShape(16.dp)
    val star: () -> Unit = { Library.toggleFavorite(station) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).card({ press(context, station, list) }, star, shape, focusScale = if (tv) 1.02f else null, glow = false, focusKey = "radio/${station.id}")
            .background(Palette.surface).hairline(shape).padding(start = 12.dp, end = if (tv) 16.dp else 4.dp, top = if (tv) 10.dp else 8.dp, bottom = if (tv) 10.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            RadioLogo(station, if (tv) 56.dp else 46.dp)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(station.name, fontSize = if (tv) 19.sp else 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (on) Palette.accent else Color.White)
                val line = if (on) RadioPlayer.line else station.detail
                if (line.isNotEmpty()) Text(line, fontSize = if (tv) 15.sp else 12.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (on) RadioSign(if (tv) 26.dp else 22.dp)
            if (!tv) IconButton(star) { StarIcon(favorite) }
        }
        if (tv) {
            Spacer(Modifier.width(12.dp))
            SfButton(null, star, icon = if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder, contentDescription = if (favorite) "Remove from favorites" else "Add to favorites")
        }
    }
}

/** The station's picture, or its first letters: many addresses in the directory lead nowhere by now. */
@Composable
private fun RadioLogo(station: RadioStation, size: Dp) {
    var failed by remember(station.picture) { mutableStateOf(station.picture == null) }
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).background(Palette.surfaceHigh), contentAlignment = Alignment.Center) {
        if (failed) Text(station.name.split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase(), fontWeight = FontWeight.Bold, fontSize = (size.value * 0.32f).sp)
        else AsyncImage(station.picture, null, Modifier.fillMaxSize().padding(size * 0.1f), contentScale = ContentScale.Fit, onError = { failed = true })
    }
}

@Composable
private fun StarIcon(on: Boolean) =
    Icon(if (on) Icons.Filled.Star else Icons.Filled.StarBorder, tr(if (on) "Remove from favorites" else "Add to favorites"), tint = if (on) Palette.gold else Palette.secondary)

/** A station on Home. */
@Composable
fun RadioTile(station: RadioStation, list: List<RadioStation>) {
    val context = LocalContext.current
    val tv = isTv()
    val on = RadioPlayer.station?.id == station.id
    val size = if (tv) 120.dp else 92.dp
    val shelf = LocalShelfKey.current
    val shape = RoundedCornerShape(size * 0.22f)
    Column(Modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.card({ press(context, station, list) }, shape = shape, dimUnfocused = true, focusKey = shelf?.let { "$it/${station.id}" }).hairline(shape)) {
            RadioLogo(station, size)
            if (on) Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(CircleShape).background(Palette.background).padding(5.dp)) { RadioSign(16.dp) }
        }
        Text(station.name, Modifier.padding(top = 8.dp), fontSize = if (tv) 14.sp else 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (on) Palette.accent else Color.White)
    }
}

/** Whether the station is heard, waited for or paused. */
@Composable
private fun RadioSign(size: Dp) {
    if (RadioPlayer.waiting) CircularProgressIndicator(Modifier.size(size), color = Palette.accent, strokeWidth = 2.dp)
    else if (RadioPlayer.error != null) Icon(Icons.Filled.ErrorOutline, null, Modifier.size(size), tint = Palette.live)
    else Icon(if (RadioPlayer.paused) Icons.Filled.PlayArrow else Icons.Filled.GraphicEq, null, Modifier.size(size), tint = Palette.accent)
}

/** What plays, at the top of the TV's radio page. */
@Composable
private fun RadioPanel(modifier: Modifier) {
    val station = RadioPlayer.station ?: return Spacer(modifier)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text(station.name, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(RadioPlayer.line, fontSize = 14.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LeftToRight {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (RadioPlayer.hasNext) SfButton(null, { RadioPlayer.previous() }, icon = Icons.Filled.SkipPrevious, contentDescription = "Previous station")
                SfButton(null, { RadioPlayer.toggle() }, icon = if (RadioPlayer.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (RadioPlayer.playing) "Pause" else "Play")
                if (RadioPlayer.hasNext) SfButton(null, { RadioPlayer.next() }, icon = Icons.Filled.SkipNext, contentDescription = "Next station")
            }
        }
    }
}

/** The station that plays, above the tab bar on every page of a phone or tablet. */
@Composable
fun RadioBar() {
    val station = RadioPlayer.station ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(Palette.raised).card({ open = true }, shape = RoundedCornerShape(0.dp), border = false).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioLogo(station, 38.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(station.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(RadioPlayer.line.ifEmpty { tr("Radio") }, fontSize = 12.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (RadioPlayer.waiting) CircularProgressIndicator(Modifier.size(20.dp), color = Palette.accent, strokeWidth = 2.dp)
        Key(if (RadioPlayer.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (RadioPlayer.playing) "Pause" else "Play") { RadioPlayer.toggle() }
        Key(Icons.Filled.Close, "Stop the radio", tint = Palette.secondary) { RadioPlayer.stop() }
    }
    if (open) Dialog({ open = false }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        RemotePage(tr("Radio"), { open = false }) { RadioPage(station) }
    }
}

@Composable
private fun Key(icon: ImageVector, label: String, size: Dp = 26.dp, tint: Color = Color.White, onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(maxOf(48.dp, size * 1.6f))) { Icon(icon, tr(label), Modifier.size(size), tint = tint) }

@Composable
private fun RadioPage(station: RadioStation) {
    val shape = RoundedCornerShape(24.dp)
    RadioPlayer.artwork?.let { Image(it.asImageBitmap(), null, Modifier.padding(top = 12.dp).widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f).clip(shape).hairline(shape)) }
    Text(station.name, Modifier.padding(top = 24.dp), style = display(24.sp), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    (RadioPlayer.error ?: RadioPlayer.song)?.let { Text(it, Modifier.padding(top = 8.dp), fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis) }
    Text(station.detail, Modifier.padding(top = 8.dp), fontSize = 13.sp, color = Palette.secondary, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    LeftToRight {
        Row(Modifier.padding(top = 26.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            if (RadioPlayer.hasNext) Key(Icons.Filled.SkipPrevious, "Previous station", 40.dp) { RadioPlayer.previous() }
            Box(contentAlignment = Alignment.Center) {
                Key(if (RadioPlayer.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (RadioPlayer.playing) "Pause" else "Play", 56.dp) { RadioPlayer.toggle() }
                if (RadioPlayer.waiting) CircularProgressIndicator(Modifier.size(88.dp), color = Palette.accent, strokeWidth = 2.dp)
            }
            if (RadioPlayer.hasNext) Key(Icons.Filled.SkipNext, "Next station", 40.dp) { RadioPlayer.next() }
        }
    }
    IconButton({ Library.toggleFavorite(station) }, Modifier.padding(top = 14.dp)) { StarIcon(Library.isFavorite(station)) }
}
