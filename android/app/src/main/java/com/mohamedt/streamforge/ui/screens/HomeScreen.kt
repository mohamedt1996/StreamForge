package com.mohamedt.streamforge.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.mohamedt.streamforge.core.Details
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.GuideRepo
import com.mohamedt.streamforge.dispatcharr.Programme
import com.mohamedt.streamforge.library.Downloads
import com.mohamedt.streamforge.library.KidsFilter
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.library.Progress
import com.mohamedt.streamforge.library.forProfile
import com.mohamedt.streamforge.mediaserver.MediaServers
import com.mohamedt.streamforge.metadata.Metadata
import com.mohamedt.streamforge.metadata.Tmdb
import com.mohamedt.streamforge.metadata.Trakt
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.player.SourceKind
import com.mohamedt.streamforge.radio.RadioStation
import com.mohamedt.streamforge.stremio.Addons
import com.mohamedt.streamforge.ui.Ambient
import com.mohamedt.streamforge.sync.ServerExtras
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.ui.ButtonKind
import com.mohamedt.streamforge.ui.ChannelLogo
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.GlassButton
import com.mohamedt.streamforge.ui.ImdbBadge
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.KeylineScroll
import com.mohamedt.streamforge.ui.LandscapeCard
import com.mohamedt.streamforge.ui.LiveBadge
import com.mohamedt.streamforge.ui.LocalCardLabels
import com.mohamedt.streamforge.ui.LocalItemFocus
import com.mohamedt.streamforge.ui.LocalNav
import com.mohamedt.streamforge.ui.LocalShelfKey
import com.mohamedt.streamforge.ui.LocalTopInset
import com.mohamedt.streamforge.ui.LocalWatchlistAction
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.Pill
import com.mohamedt.streamforge.ui.PosterCard
import com.mohamedt.streamforge.ui.ProfileAvatar
import com.mohamedt.streamforge.ui.ProgressLine
import com.mohamedt.streamforge.ui.PullRefresh
import com.mohamedt.streamforge.ui.Ranked
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.ScrollToTop
import com.mohamedt.streamforge.ui.SfButton
import com.mohamedt.streamforge.ui.Shelf
import com.mohamedt.streamforge.ui.ShelfPlaceholder
import com.mohamedt.streamforge.ui.Tab
import com.mohamedt.streamforge.ui.TitleArt
import com.mohamedt.streamforge.ui.TopScrim
import com.mohamedt.streamforge.ui.TrailerButton
import com.mohamedt.streamforge.ui.TrailerController
import com.mohamedt.streamforge.ui.TrailerPolicy
import com.mohamedt.streamforge.ui.TrailerSurface
import com.mohamedt.streamforge.ui.TvRowCardOffset
import com.mohamedt.streamforge.ui.WatchlistCard
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.fadeBottom
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isLowEnd
import com.mohamedt.streamforge.ui.isTv
import com.mohamedt.streamforge.ui.withText
import com.mohamedt.streamforge.ui.rememberTrailerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Home rows fetched from TMDB and addons. Kept on disk too, so Home opens full, and each row is
 * replaced on its own when it arrives: one slow or broken addon doesn't hold up or empty the others.
 */
internal object HomeData {
    private const val FILE = "home-rows.json"
    private const val MAX_AGE = 30 * 60_000L
    private const val MOVIES = "trending-movies"
    private const val SERIES = "trending-series"
    private val serializer = MapSerializer(String.serializer(), ListSerializer(MediaItem.serializer()))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var rows by mutableStateOf<Map<String, List<MediaItem>>>(emptyMap())
    private var entries by mutableStateOf<List<Addons.CatalogEntry>>(emptyList())
    private var restored = false
    private var loadedAt = 0L
    private var loadedFor: Any? = null
    private var job: Job? = null

    /** Nothing to show yet, not even rows from the last visit. */
    val firstLoad get() = loading && rows.isEmpty()
    private var loading by mutableStateOf(false)

    val trendingMovies get() = rows[MOVIES].orEmpty()
    val trendingSeries get() = rows[SERIES].orEmpty()
    val catalogs get() = entries.mapNotNull { e -> rows[key(e)]?.takeIf { it.isNotEmpty() }?.let { e to it } }

    private fun key(e: Addons.CatalogEntry) = "${e.addon.id}/${e.catalog.type}/${e.catalog.id}"

    /** Reloads when addons or the TMDB key changed, when the rows are older than half an hour, or when asked to. */
    fun refresh(force: Boolean = false) {
        val wanted = Addons.catalogs.take(8)
        val source = wanted.map { key(it) } to Tmdb.configured
        if (!force && source == loadedFor && System.currentTimeMillis() - loadedAt < MAX_AGE) return
        loadedFor = source
        loadedAt = System.currentTimeMillis()
        entries = wanted
        job?.cancel()
        loading = wanted.isNotEmpty() || Tmdb.configured
        job = scope.launch {
            if (!restored) {
                val saved = withContext(Dispatchers.IO) { Store.load(serializer, FILE) }
                restored = true
                if (saved != null) rows = saved + rows
            }
            var failed = false
            suspend fun row(key: String, load: suspend () -> List<MediaItem>) {
                try {
                    rows = rows + (key to load())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                }
            }
            coroutineScope {
                if (Tmdb.configured) {
                    launch { row(MOVIES) { Tmdb.trending(MediaType.MOVIE) } }
                    launch { row(SERIES) { Tmdb.trending(MediaType.SERIES) } }
                }
                for (e in wanted) launch { row(key(e)) { Addons.catalog(e).take(30).map { it.toItem(e.addon.id) } } }
            }
            val keep = wanted.mapTo(HashSet()) { key(it) }.apply { if (Tmdb.configured) { add(MOVIES); add(SERIES) } }
            rows = rows.filterKeys { it in keep }
            loading = false
            // Something didn't answer: the next visit to Home tries again.
            if (failed) loadedAt = 0L
            val done = rows
            withContext(Dispatchers.IO) { Store.save(serializer, done, FILE) }
        }
    }
}

@Composable
fun HomeScreen(onSearch: () -> Unit, onSettings: () -> Unit) {
    // Re-run when addons change: on first launch Cinemeta is installed in the background after Home is shown.
    LaunchedEffect(Addons.addons, Tmdb.configured) { HomeData.refresh() }
    LaunchedEffect(ServerSync.signedIn) {
        while (true) {
            ServerExtras.refresh()
            // Newer sync servers say when something changed; older ones have to be asked.
            do delay(120_000) while (ServerSync.tellsChanges)
        }
    }
    if (isTv()) HomeTv(onSettings) else HomePhone(onSearch, onSettings)
}

// MARK: Phone / tablet

@Composable
private fun HomePhone(onSearch: () -> Unit, onSettings: () -> Unit) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val openDetails: (MediaItem) -> Unit = { nav.push(Screen.Detail(it)) }
    // Long press: saves or removes, and says so with an Undo.
    val save = LocalWatchlistAction.current

    var homeSection by rememberSaveable { mutableStateOf("Discover") }
    val discover = homeSection == "Discover"
    val progress = Library.continueWatching.firstOrNull { !it.finished }
    // What can stand at the top: the title being watched, then the newest and most popular ones with artwork.
    val heroes = if (!discover) emptyList() else (listOfNotNull(progress?.item) +
        (HomeData.trendingMovies.take(3) + HomeData.trendingSeries.take(3) + recentMovies().take(4) + HomeData.catalogs.flatMap { it.second.take(2) })
            .forProfile().filter { it.backdrop != null || it.poster != null }).distinctBy { it.id }.take(6)
    val pager = rememberPagerState { heroes.size }
    PullRefresh({ DispatcharrRepo.refreshAll(true); GuideRepo.refresh(); HomeData.refresh(force = true) }) {
    val list = rememberLazyListState()
    ScrollToTop(Tab.HOME) { list.animateScrollToItem(0) }
    val heroEdge = with(LocalDensity.current) { 240.dp.toPx() }
    val heroOnScreen by remember(heroEdge) { derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < heroEdge } }
    heroes.getOrNull(pager.currentPage)?.let { Ambient(it.backdrop ?: it.poster, Modifier.fillMaxSize(), strength = 0.45f) }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item(key = "top") {
            Box {
                if (heroes.isNotEmpty()) FeaturedPager(heroes, pager, progress, onScreen = heroOnScreen)
                Column(Modifier.padding(top = LocalTopInset.current)) {
                    Row(Modifier.fillMaxWidth().padding(start = Dims.gutter(), end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("StreamForge", style = display(22.sp), modifier = Modifier.weight(1f))
                        GlassButton(Icons.Filled.Search, "Search", onSearch)
                        GlassButton(Icons.Filled.SettingsRemote, "TV remote", { com.mohamedt.streamforge.remote.RemotePhone.open = true })
                        GlassButton(Icons.Filled.Settings, "Settings", onSettings)
                        if (Profiles.all.size > 1) {
                            Box(Modifier.padding(start = 4.dp, end = 4.dp).card({ Profiles.choosing = true }, shape = CircleShape)) { ProfileAvatar(Profiles.active, 40.dp) }
                        }
                    }
                    Row(Modifier.padding(horizontal = Dims.gutter() - 4.dp).selectableGroup()) {
                        listOf("Discover", "Continue", "My List").forEach { section ->
                            val on = homeSection == section
                            Box(Modifier.clip(CircleShape).selectable(selected = on, role = Role.Tab, onClick = { homeSection = section })
                                .padding(horizontal = 4.dp, vertical = 7.dp)) {
                                Text(tr(section), color = if (on) Palette.onFocus else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clip(CircleShape).background(if (on) Color.White else Color.Black.copy(alpha = 0.38f)).hairline(CircleShape)
                                        .padding(horizontal = 14.dp, vertical = 7.dp))
                            }
                        }
                    }
                }
            }
        }
        if (DispatcharrRepo.offline) item(key = "offline") { OfflineNotice(Modifier.padding(horizontal = Dims.gutter(), vertical = 4.dp)) }
        if (homeSection == "Continue") {
            if (Library.continueWatching.none { !it.finished } && Library.upNext.isEmpty()) {
                item { Text("Ready when you are. Start a movie or episode and pick it up here.", color = Palette.secondary, modifier = Modifier.padding(Dims.gutter())) }
            }
            item { Shelf("Continue Watching", Library.continueWatching.filter { !it.finished }, key = { it.key }) { ContinueCard(it) } }
            item { Shelf("Up Next", Library.upNext, key = { it.key }) { UpNextCard(it) } }
        } else if (homeSection == "My List") {
            if (Library.favorites.isEmpty()) { item {
                Text("Your list starts here. Add a movie or series from its details page.", color = Palette.secondary, modifier = Modifier.padding(Dims.gutter()))
            }
            }
            item { Shelf("Saved movies", Library.favorites.filter { it.type == MediaType.MOVIE }, key = { it.id }) { WatchlistCard(it, { openDetails(it) }) } }
            item { Shelf("Saved series", Library.favorites.filter { it.type == MediaType.SERIES }, key = { it.id }) { WatchlistCard(it, { openDetails(it) }) } }
        } else {
        if (!DispatcharrRepo.isConfigured) {
            item {
                Column(Modifier.padding(Dims.gutter()).fillMaxWidth().background(Palette.surfaceHigh, RoundedCornerShape(18.dp)).padding(20.dp)) {
                    Text(tr("Welcome to StreamForge"), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(WELCOME, color = Palette.secondary)
                    Spacer(Modifier.height(12.dp))
                    Text(tr("Open Settings"), color = Palette.accent, fontWeight = FontWeight.Bold, modifier = Modifier.card(onSettings).padding(8.dp))
                }
            }
        }
        item { Row(Modifier.padding(horizontal = Dims.gutter(), vertical = 6.dp).widthIn(max = 620.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeDoor(Icons.Filled.AutoAwesome, "Pick for me", Modifier.weight(1f)) { nav.push(Screen.Pick) }
            HomeDoor(Icons.Filled.CalendarMonth, "Release calendar", Modifier.weight(1f)) { nav.push(Screen.Calendar) }
        } }
        item { Shelf("Continue Watching", Library.continueWatching.filter { !it.finished }, key = { it.key }) { p -> ContinueCard(p) } }
        item { Shelf("Up Next", Library.upNext, key = { it.key }) { p -> UpNextCard(p) } }
        item { Shelf("Next on Trakt", traktUpNext(), key = { it.key }) { p -> UpNextCard(p, next = true) } }
        item {
            val sports = GuideRepo.liveSports()
            Shelf("Live Sports Now", sports, subtitle = "Matches and events on air", key = { it.first.id }) { (ch, prog) ->
                ChannelTile(ch, prog) { Player.playChannel(context, ch, sports.map { it.first }) }
            }
        }
        item {
            val channels = homeChannels()
            Shelf(if (Library.favoriteChannels.isEmpty()) "Recent Channels" else "Favorite Channels", channels, key = { it.id }) { ch ->
                ChannelTile(ch, GuideRepo.now(ch)) { Player.playChannel(context, ch, channels) }
            }
        }
        item(key = "radio") { RadioShelf(homeRadio()) { nav.push(Screen.Radio) } }
        item {
            Shelf("Recently Added Movies", recentMovies(), subtitle = DispatcharrRepo.active?.name, key = { it.id }) {
                PosterCard(it, { openDetails(it) }, { save(it) })
            }
        }
        item {
            Shelf("Recently Updated Series", recentSeries(), subtitle = DispatcharrRepo.active?.name, key = { it.id }) {
                PosterCard(it, { openDetails(it) }, { save(it) })
            }
        }
        MediaServers.accounts.forEach { server ->
            item(key = "server-${server.id}") {
                Shelf(server.name, MediaServers.items(server).forProfile().take(24), subtitle = "New on your ${server.kind.label}",
                    seeAll = { nav.push(Screen.MediaServer(server.id)) }, key = { it.id }) { PosterCard(it, { openDetails(it) }, { save(it) }) }
            }
        }
        if (HomeData.firstLoad) items(3) { ShelfPlaceholder() }
        item { Shelf("My List", Library.favorites, key = { it.id }) { WatchlistCard(it, { openDetails(it) }) } }
        ServerExtras.lists.forEach { shared ->
            item(key = "shared-${shared.id}") {
                Shelf(shared.name, shared.items.filter { listOf(it.item.toItem()).forProfile().isNotEmpty() }, subtitle = "Shared with ${shared.members.joinToString(", ")}", key = { it.key }) {
                    PosterCard(it.item.toItem(), { openDetails(it.item.toItem()) })
                }
            }
        }
        item { Shelf("Trakt Watchlist", Trakt.watchlist.forProfile(), key = { it.id }) { PosterCard(it, { openDetails(it) }) } }
        item { RankedShelf("Trending Movies", HomeData.trendingMovies.forProfile()) { PosterCard(it, { openDetails(it) }, { save(it) }) } }
        item { RankedShelf("Trending Series", HomeData.trendingSeries.forProfile()) { PosterCard(it, { openDetails(it) }, { save(it) }) } }
        HomeData.catalogs.map { it.first to it.second.forProfile() }.filter { it.second.isNotEmpty() }.forEachIndexed { i, (entry, items) ->
            item(key = "cat-$i-${entry.addon.id}-${entry.catalog.type}-${entry.catalog.id}") {
                Shelf(entry.title, items, subtitle = entry.addon.name, seeAll = { nav.push(Screen.Catalog(entry)) }, key = { it.id }) { PosterCard(it, { openDetails(it) }) }
            }
        }
        }
        item { Spacer(Modifier.height(30.dp)) }
    }
    Box(Modifier.fillMaxSize()) { TopScrim(!heroOnScreen) }
    }
}

@Composable
private fun HomeDoor(icon: ImageVector, title: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(modifier.height(64.dp).card(onClick, shape = shape).background(Palette.surface).hairline(shape).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(Palette.gradient), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(tr(title), Modifier.weight(1f), fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private const val WELCOME = "Sign in to your Dispatcharr server in Settings for live TV, the guide and your movie and series library. " +
    "Add Stremio addons for more catalogs and streams, and a TMDB key for artwork."

/** The favorite stations, or the last ones. */
private fun homeRadio(): List<RadioStation> = if (Profiles.kidsMode) emptyList() else Library.favoriteRadio.ifEmpty { Library.recentStations.take(12) }

@Composable
private fun RadioShelf(stations: List<RadioStation>, seeAll: (() -> Unit)? = null) {
    Shelf("Radio", stations, seeAll = seeAll, key = { it.id }, rowKey = "radio") { RadioTile(it, stations) }
}

/** The server didn't answer, so channels and films are the ones saved at the last visit. */
@Composable
private fun OfflineNotice(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().background(Palette.surfaceHigh, RoundedCornerShape(14.dp)).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(tr("Your server isn't answering. Showing what was saved last time."), fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(tr("Retry"), color = Palette.accent, fontWeight = FontWeight.Bold, fontSize = 14.sp,
            modifier = Modifier.card({ DispatcharrRepo.refreshAll(true) }).padding(horizontal = 12.dp, vertical = 12.dp))
    }
}

/** A row in chart order: the first ten carry their position. */
@Composable
private fun RankedShelf(title: String, items: List<MediaItem>, rowKey: String? = null, card: @Composable (MediaItem) -> Unit) {
    val rank = remember(items) { items.take(10).withIndex().associate { it.value.id to it.index + 1 } }
    Shelf(title, items, subtitle = "This week on TMDB", key = { it.id }, rowKey = rowKey) { item ->
        rank[item.id]?.let { Ranked(it) { card(item) } } ?: card(item)
    }
}

/** Trakt's next episodes, without shows this device already lists. */
private fun traktUpNext(): List<Progress> {
    val shown = (Library.continueWatching + Library.upNext).mapTo(HashSet()) { it.item.id }
    return Trakt.upNext.filter { it.item.id !in shown && (!Profiles.kidsMode || KidsFilter.allows(it.item)) }
}

private fun homeChannels(): List<Channel> {
    val ids = Library.favoriteChannels.ifEmpty { Library.recentChannels.take(12) }
    return ids.mapNotNull { DispatcharrRepo.channel(it) }
}

// Pre-sorted off the main thread by DispatcharrRepo (sorting the whole library here ran on every recomposition).
private fun recentMovies() = DispatcharrRepo.recentMovies.take(24)
private fun recentSeries() = DispatcharrRepo.recentSeries.take(24)

// MARK: TV

/**
 * Phone and tablet: the featured titles, swiped sideways. The artwork runs under the status bar and
 * dissolves into the page, and moves a little slower than the text over it.
 */
@Composable
private fun FeaturedPager(items: List<MediaItem>, pager: PagerState, progress: Progress?, onScreen: Boolean) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val wide = config.screenWidthDp >= 600
    // Phones: tall. Tablets and phones held sideways: never more than most of the window.
    val height = if (wide) (config.screenHeightDp * 0.72f).dp.coerceIn(300.dp, 520.dp) else (config.screenHeightDp * 0.66f).dp.coerceIn(420.dp, 600.dp)
    // The page's trailer, as on iPhone: artwork first, then the muted video. Details also bring the title's logo.
    val trailer = rememberTrailerController()
    val rich = remember { mutableStateMapOf<String, MediaItem>() }
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val active = onScreen && resumed
    val shownId = items.getOrNull(pager.settledPage)?.id
    LaunchedEffect(active) { trailer.updateActive(active) }
    LaunchedEffect(shownId) {
        trailer.updateKeys(emptyList())
        val item = items.firstOrNull { it.id == shownId } ?: return@LaunchedEffect
        val since = System.currentTimeMillis()
        delay(250)
        val d = runCatching { Metadata.details(item) }.getOrNull() ?: return@LaunchedEffect
        ensureActive()
        rich[item.id] = d.item
        trailer.updateKeys(d.trailerKeys, d.item.imdbId, (TrailerPolicy.START_DELAY_MS - (System.currentTimeMillis() - since)).coerceAtLeast(300L))
    }
    // Moves on after 7 s of artwork, never while a trailer loads or plays, a finger is on it or animations are off.
    LaunchedEffect(items.size, active) {
        val still = android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        if (!active || items.size < 2 || still) return@LaunchedEffect
        var idle = 0
        var page = pager.settledPage
        while (true) {
            delay(500)
            val waits = trailer.phase == TrailerController.Phase.LOADING || trailer.phase == TrailerController.Phase.PLAYING || pager.isScrollInProgress
            if (waits || page != pager.settledPage) { idle = 0; page = pager.settledPage } else idle++
            if (idle >= 14) {
                idle = 0
                // A swipe interrupts the move, not this loop.
                try { pager.animateScrollToPage((pager.settledPage + 1) % items.size) } catch (e: CancellationException) { ensureActive() }
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(height)) {
        HorizontalPager(pager, key = { items.getOrNull(it)?.id ?: it }) { page ->
            val plain = items.getOrNull(page) ?: return@HorizontalPager
            val item = rich[plain.id] ?: plain
            val resume = progress?.takeIf { it.item.id == plain.id }
            val playing = page == pager.settledPage && trailer.revealed
            // Phones: the whole 16:9 picture sits under the bars, on darkened artwork, clear of the title.
            val dim by animateFloatAsState(if (playing && !wide) 0.22f else 1f, tween(TrailerPolicy.FADE_MS), label = "hero-dim")
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = dim }.clipToBounds().fadeBottom(0.5f)) {
                    AsyncImage(item.backdrop ?: item.poster, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            translationX = ((pager.currentPage - page) + pager.currentPageOffsetFraction) * size.width * 0.35f
                        })
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.5f), 0.26f to Color.Transparent, 0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f))))
                }
                if (page == pager.settledPage) {
                    TrailerSurface(trailer, if (wide) Modifier.fillMaxSize() else Modifier.padding(top = LocalTopInset.current + 100.dp).fillMaxWidth().aspectRatio(16f / 9f))
                    if (wide) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Palette.background)))
                    TrailerButton(trailer, Modifier.align(Alignment.BottomEnd).padding(end = Dims.gutter() + 4.dp, bottom = 178.dp))
                }
                Column(Modifier.align(Alignment.BottomStart).padding(start = Dims.gutter() + 4.dp, end = Dims.gutter() + 4.dp, bottom = 34.dp).widthIn(max = 520.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TitleArt(item.title, item.logo, if (wide) 46.sp else 38.sp, if (wide) 420.dp else 280.dp, 96.dp)
                    val meta = listOfNotNull(resume?.episode?.code) + itemMeta(item)
                    if (meta.isNotEmpty()) Text(meta.joinToString("  ·  "), fontSize = 14.sp, color = Color.White.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (resume != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ProgressLine(resume.fraction, Modifier.weight(1f), 4.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(resume.remainingText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SfButton(if (resume != null) "Resume" else "Play", {
                            if (resume != null) resumePlayback(context, nav, resume) else nav.push(Screen.Detail(item, autoPlay = true))
                        }, modifier = Modifier.weight(1f), icon = Icons.Filled.PlayArrow, kind = ButtonKind.PRIMARY)
                        SfButton("Details", { nav.push(Screen.Detail(item)) }, modifier = Modifier.weight(1f), icon = Icons.Filled.Info)
                    }
                }
            }
        }
        if (items.size > 1) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items.indices.forEach { i ->
                    val on = i == pager.currentPage
                    Box(Modifier.width(if (on) 18.dp else 6.dp).height(6.dp).clip(CircleShape).background(Color.White.copy(alpha = if (on) 0.95f else 0.35f)))
                }
            }
        }
    }
}

/** What the billboard shows: the focused card's title, or the featured one before anything is focused. */
private data class Hero(
    val key: String,
    val title: String,
    val logo: String? = null,
    val backdrop: String? = null,
    val meta: List<String> = emptyList(),
    val overview: String? = null,
    val item: MediaItem? = null,
    val progress: Progress? = null,
    val channel: Channel? = null,
    val note: String? = null,
)

private fun runtimeText(minutes: Int): String = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"

internal fun itemMeta(i: MediaItem, hideRating: Boolean = false): List<String> = listOfNotNull(
    i.year?.toString(),
    i.rating?.takeIf { it > 0 && !hideRating }?.let { "★ %.1f".format(it) },
    i.runtimeMinutes?.takeIf { it > 0 }?.let { runtimeText(it) },
    i.genres.take(3).joinToString(", ").ifEmpty { null },
)

private fun heroOf(i: MediaItem) = Hero("i:${i.id}", i.title, i.logo, i.backdrop ?: i.poster, itemMeta(i), i.overview, item = i)

private fun heroOf(p: Progress): Hero {
    val i = p.item
    val note = p.episode?.let { "${it.code}  ${it.title}" }
    return Hero("p:${p.key}", i.title, i.logo, i.backdrop ?: p.episode?.still ?: i.poster, itemMeta(i),
        p.episode?.overview ?: i.overview, item = i, progress = p, note = note)
}

private fun heroOf(ch: Channel, now: Programme?): Hero = Hero(
    "c:${ch.id}", now?.title?.ifBlank { null } ?: ch.name, null, null,
    listOfNotNull(ch.name, now?.let { "${timeText(it.start)} – ${timeText(it.end)}" }),
    now?.desc, channel = ch,
)

private class HomeRow(val key: String, val content: @Composable () -> Unit)

/** Billboard state. Only the billboard and backdrop read it, so moving focus doesn't recompose the rows. */
private class HeroState {
    var focused by mutableStateOf<Hero?>(null)
    var enriched by mutableStateOf<Pair<String, Details>?>(null)
}

/** The hero to show, merged with richer metadata when it has arrived. */
private class HeroView(val hero: Hero?, val backdrop: String?, val logo: String?, val meta: List<String>, val overview: String?,
    val imdbRating: Double? = null)

private fun HeroState.view(featured: Hero?): HeroView {
    val hero = focused ?: featured
    val details = enriched?.takeIf { it.first == hero?.item?.id }?.second
    val rich = details?.item
    val imdb = details?.imdbRating
    return HeroView(
        hero,
        rich?.backdrop ?: hero?.backdrop,
        rich?.logo ?: hero?.logo,
        // With an IMDb badge, the star rating is left out so only one score shows.
        rich?.let { itemMeta(it, hideRating = imdb != null) }?.takeIf { it.isNotEmpty() } ?: hero?.meta.orEmpty(),
        hero?.overview ?: rich?.overview,
        imdb,
    )
}

/**
 * Google TV-style home: a billboard for the focused title (its backdrop crossfading in behind) on
 * top, rows below that keep the focused row and card on fixed keylines.
 */
@Composable
private fun HomeTv(onSettings: () -> Unit) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playFocus = remember { FocusRequester() }
    val heroState = remember { HeroState() }
    var rowsFocused by remember { mutableStateOf(false) }
    var forceButtons by remember { mutableStateOf(false) }
    var focusedRow by remember { mutableIntStateOf(-1) }
    val listState = rememberLazyListState()

    val resume = Library.continueWatching.filter { !it.finished }
    val upNext = Library.upNext
    val sports = GuideRepo.liveSports()
    val channels = homeChannels()
    val radio = homeRadio()
    val movies = recentMovies()
    val series = recentSeries()
    val open: (MediaItem) -> Unit = { nav.push(Screen.Detail(it)) }
    val save = LocalWatchlistAction.current
    // The billboard (backdrop crossfade, logo, text) follows focus only once it rests on a card for a
    // moment. Updating it on every D-pad press while scrolling a row was the main cause of lag on
    // the Chromecast: each press decoded and crossfaded a full-screen backdrop.
    val lowEnd = isLowEnd()
    val heroJob = remember { arrayOfNulls<Job>(1) }
    val focus: (Hero) -> Unit = { h ->
        heroJob[0]?.cancel()
        heroJob[0] = scope.launch {
            delay(if (lowEnd) 280L else 160L)
            heroState.focused = h
        }
    }

    val featured: Hero? = resume.firstOrNull()?.let { heroOf(it) }
        ?: (Library.favorites + HomeData.trendingMovies.forProfile() + HomeData.catalogs.flatMap { it.second.forProfile() } + movies)
            .firstOrNull()?.let { heroOf(it) }

    val rows = buildList {
        if (resume.isNotEmpty()) add(HomeRow("resume") {
            Shelf("Continue watching", resume, key = { it.key }, rowKey = "resume") { p ->
                CompositionLocalProvider(LocalItemFocus provides { _ -> focus(heroOf(p)) }) { ContinueCard(p) }
            }
        })
        if (upNext.isNotEmpty()) add(HomeRow("upnext") {
            Shelf("Up next", upNext, key = { it.key }, rowKey = "upnext") { p ->
                CompositionLocalProvider(LocalItemFocus provides { _ -> focus(heroOf(p)) }) { UpNextCard(p) }
            }
        })
        val trakt = traktUpNext()
        if (trakt.isNotEmpty()) add(HomeRow("trakt") {
            Shelf("Next on Trakt", trakt, key = { it.key }, rowKey = "trakt") { p ->
                CompositionLocalProvider(LocalItemFocus provides { _ -> focus(heroOf(p)) }) { UpNextCard(p, next = true) }
            }
        })
        if (sports.isNotEmpty()) add(HomeRow("sports") {
            Shelf("Live sports now", sports, subtitle = "Matches and events on air", key = { it.first.id }, rowKey = "sports") { (ch, prog) ->
                ChannelTile(ch, prog, onFocused = { focus(heroOf(ch, prog)) }) { Player.playChannel(context, ch, sports.map { it.first }) }
            }
        })
        if (channels.isNotEmpty()) add(HomeRow("channels") {
            Shelf(if (Library.favoriteChannels.isEmpty()) "Recent channels" else "Favorite channels", channels, key = { it.id }, rowKey = "channels") { ch ->
                ChannelTile(ch, GuideRepo.now(ch), onFocused = { focus(heroOf(ch, GuideRepo.now(ch))) }) { Player.playChannel(context, ch, channels) }
            }
        })
        if (radio.isNotEmpty()) add(HomeRow("radio") { RadioShelf(radio) })
        if (Library.favorites.isNotEmpty()) add(HomeRow("mylist") {
            Shelf("My List", Library.favorites, key = { it.id }, rowKey = "mylist") { WatchlistCard(it, { open(it) }) }
        })
        ServerExtras.lists.filter { it.items.isNotEmpty() }.forEach { shared ->
            add(HomeRow("shared-${shared.id}") {
                Shelf(shared.name, shared.items, subtitle = "Shared with ${shared.members.joinToString(", ")}", key = { it.key }, rowKey = "shared-${shared.id}") {
                    PosterCard(it.item.toItem(), { open(it.item.toItem()) })
                }
            })
        }
        if (movies.isNotEmpty()) add(HomeRow("movies") {
            Shelf("Recently added movies", movies, subtitle = DispatcharrRepo.active?.name, key = { it.id }, rowKey = "movies") {
                PosterCard(it, { open(it) }, { save(it) })
            }
        })
        if (series.isNotEmpty()) add(HomeRow("series") {
            Shelf("Recently updated series", series, subtitle = DispatcharrRepo.active?.name, key = { it.id }, rowKey = "series") {
                PosterCard(it, { open(it) }, { save(it) })
            }
        })
        MediaServers.accounts.forEach { server ->
            val items = MediaServers.items(server).forProfile().take(24)
            if (items.isNotEmpty()) add(HomeRow("server-${server.id}") {
                Shelf(server.name, items, subtitle = "New on your ${server.kind.label}", seeAll = { nav.push(Screen.MediaServer(server.id)) },
                    key = { it.id }, rowKey = "server-${server.id}") { PosterCard(it, { open(it) }, { save(it) }) }
            })
        }
        val watchlist = Trakt.watchlist.forProfile()
        if (watchlist.isNotEmpty()) add(HomeRow("twatchlist") {
            Shelf("Trakt watchlist", watchlist, key = { it.id }, rowKey = "twatchlist") { PosterCard(it, { open(it) }) }
        })
        if (HomeData.trendingMovies.forProfile().isNotEmpty()) add(HomeRow("tmovies") {
            RankedShelf("Trending movies", HomeData.trendingMovies.forProfile(), rowKey = "tmovies") { PosterCard(it, { open(it) }, { save(it) }) }
        })
        if (HomeData.trendingSeries.forProfile().isNotEmpty()) add(HomeRow("tseries") {
            RankedShelf("Trending series", HomeData.trendingSeries.forProfile(), rowKey = "tseries") { PosterCard(it, { open(it) }, { save(it) }) }
        })
        HomeData.catalogs.map { it.first to it.second.forProfile() }.filter { it.second.isNotEmpty() }.forEachIndexed { i, (entry, items) ->
            val k = "cat-$i-${entry.addon.id}-${entry.catalog.type}-${entry.catalog.id}"
            add(HomeRow(k) {
                Shelf(entry.title, items, subtitle = entry.addon.name, seeAll = { nav.push(Screen.Catalog(entry)) }, key = { it.id }, rowKey = k) {
                    PosterCard(it, { open(it) })
                }
            })
        }
    }

    InitialFocus(playFocus, key = featured != null)
    HeroEnricher(heroState, featured)
    val trailer = rememberTrailerController()
    HeroTrailer(heroState, featured, trailer)

    // Poster rows report plain items; channel and progress rows override this locally.
    CompositionLocalProvider(LocalItemFocus provides { item -> focus(heroOf(item)) }, LocalCardLabels provides false) {
        Box(Modifier.fillMaxSize()) {
            HeroBackdrop(heroState, featured, trailer, Modifier.align(Alignment.TopEnd).fillMaxWidth(0.82f).fillMaxHeight(0.84f))
            Column(Modifier.fillMaxSize()) {
                Billboard(
                    heroState, featured, full = { !rowsFocused || forceButtons }, playFocus = playFocus,
                    onButtonFocus = { f -> if (f) forceButtons = false },
                    onSettings = onSettings, channels = channels,
                )
                Spacer(Modifier.height(8.dp))
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    KeylineScroll(TvRowCardOffset) {
                        LazyColumn(
                            Modifier.fillMaxSize()
                                .onFocusChanged { rowsFocused = it.hasFocus }
                                .onPreviewKeyEvent { e ->
                                    // Up from the first row brings the billboard buttons back and focuses Play.
                                    if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp && rowsFocused && focusedRow == 0) {
                                        forceButtons = true
                                        scope.launch {
                                            // The buttons have to be on screen first, which takes a slow box a few frames.
                                            repeat(10) {
                                                delay(40)
                                                if (!rowsFocused || runCatching { playFocus.requestFocus() }.isSuccess && !rowsFocused) return@launch
                                            }
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                },
                            state = listState,
                            contentPadding = PaddingValues(bottom = 160.dp),
                        ) {
                            itemsIndexed(rows, key = { _, r -> r.key }) { index, row ->
                                Box(Modifier.onFocusChanged { if (it.hasFocus) focusedRow = index }) { row.content() }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The focused title's trailer behind the billboard, once focus has rested on it. Weak boxes keep the
 * artwork here, so rows stay smooth; their title pages still play it. On its own, because whatever reads
 * the focused title is worked out again on every move: in HomeTv that was all rows, twice.
 */
@Composable
private fun HeroTrailer(state: HeroState, featured: Hero?, trailer: TrailerController) {
    val lowEnd = isLowEnd()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(resumed) { trailer.updateActive(resumed && !lowEnd) }
    val key = (state.focused ?: featured)?.item?.id
    val details = state.enriched?.takeIf { it.first == key }?.second
    LaunchedEffect(key, details) { trailer.updateKeys(details?.trailerKeys.orEmpty(), details?.item?.imdbId) }
}

/** Fetches backdrop / logo / overview for the hero once focus has rested on it. */
@Composable
private fun HeroEnricher(state: HeroState, featured: Hero?) {
    val target = (state.focused ?: featured)?.item
    LaunchedEffect(target?.id) {
        val t = target ?: return@LaunchedEffect
        if (state.enriched?.first == t.id) return@LaunchedEffect
        delay(450)
        runCatching { Metadata.details(t) }.getOrNull()?.let { state.enriched = t.id to it }
    }
}

@Composable
private fun HeroBackdrop(state: HeroState, featured: Hero?, trailer: TrailerController, modifier: Modifier) {
    val backdrop = state.view(featured).backdrop
    Box(modifier) {
        Crossfade(targetState = backdrop, animationSpec = tween(if (isLowEnd()) 260 else 380), label = "home-backdrop") { url ->
            if (url != null) {
                // Weak boxes decode it at half the size: it stands behind gradients and text anyway.
                val context = LocalContext.current
                val model: Any = if (isLowEnd()) remember(url) { ImageRequest.Builder(context).data(url).size(800, 450).build() } else url
                AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Palette.accent.copy(alpha = 0.22f), Color.Transparent))))
            }
        }
        TrailerSurface(trailer, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
            0f to Palette.background, 0.3f to Palette.background.copy(alpha = 0.75f), 0.65f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Palette.background.copy(alpha = 0.35f), 0.25f to Color.Transparent, 0.62f to Color.Transparent, 1f to Palette.background)))
    }
}

@Composable
private fun Billboard(
    state: HeroState,
    featured: Hero?,
    full: () -> Boolean,
    playFocus: FocusRequester,
    onButtonFocus: (Boolean) -> Unit,
    onSettings: () -> Unit,
    channels: List<Channel>,
) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val v = state.view(featured)
    val hero = v.hero
    // While the rows have focus it keeps to the title and one line, which leaves room for two rows. No
    // animation between the two: it would lay out every row again on each frame.
    val visible = full()
    // Fixed heights, so the rows underneath never jump while the title changes.
    Column(Modifier.padding(start = Dims.gutter(), end = Dims.gutter(), top = Dims.overscanY + 8.dp).fillMaxWidth(0.56f)) {
        Box(Modifier.height(if (visible) 84.dp else 58.dp).fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
            if (hero == null) {
                Text(tr("Welcome to StreamForge"), style = display(38.sp), maxLines = 2)
            } else if (v.logo != null) {
                AsyncImage(model = v.logo, contentDescription = hero.title, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart,
                    modifier = Modifier.widthIn(max = 380.dp).fillMaxHeight())
            } else {
                Text(hero.title, style = display(if (!visible) 32.sp else if (hero.title.length > 24) 30.sp else 40.sp), maxLines = if (visible) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.height(26.dp.withText()), verticalAlignment = Alignment.CenterVertically) {
            if (hero?.channel != null) {
                LiveBadge()
                Spacer(Modifier.width(10.dp))
            }
            hero?.progress?.let { p ->
                Pill(p.remainingText, Palette.accent.copy(alpha = 0.35f))
                Spacer(Modifier.width(10.dp))
            }
            v.imdbRating?.let {
                ImdbBadge(it)
                Spacer(Modifier.width(12.dp))
            }
            Text(v.meta.joinToString("  ·  "), fontSize = 17.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (visible) Box(Modifier.height(58.dp.withText())) {
            val text = when {
                hero == null -> WELCOME
                hero.note != null && v.overview != null -> "${hero.note}. ${v.overview}"
                else -> hero.note ?: v.overview ?: ""
            }
            Text(text, fontSize = 18.sp, lineHeight = 25.sp, color = Color.White.copy(alpha = 0.86f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp))
        }
        if (visible) {
            Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).padding(top = 10.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val progress = hero?.progress
                val channel = hero?.channel
                val item = hero?.item
                when {
                    progress != null -> {
                        SfButton("Resume", { resumePlayback(context, nav, progress) }, icon = Icons.Filled.PlayArrow,
                            kind = ButtonKind.PRIMARY, focusRequester = playFocus, onFocus = onButtonFocus)
                        SfButton("More info", { nav.push(Screen.Detail(progress.item)) }, icon = Icons.Filled.Info, onFocus = onButtonFocus)
                    }
                    channel != null -> {
                        SfButton("Watch live", { Player.playChannel(context, channel, channels.ifEmpty { listOf(channel) }) }, icon = Icons.Filled.PlayArrow,
                            kind = ButtonKind.PRIMARY, focusRequester = playFocus, onFocus = onButtonFocus)
                        SfButton("TV guide", { nav.push(Screen.Guide) }, icon = Icons.Filled.CalendarMonth, onFocus = onButtonFocus)
                    }
                    item != null -> {
                        SfButton("Play", { nav.push(Screen.Detail(item, autoPlay = true)) }, icon = Icons.Filled.PlayArrow,
                            kind = ButtonKind.PRIMARY, focusRequester = playFocus, onFocus = onButtonFocus)
                        SfButton("More info", { nav.push(Screen.Detail(item)) }, icon = Icons.Filled.Info, onFocus = onButtonFocus)
                    }
                    else -> SfButton("Open Settings", onSettings, icon = Icons.Filled.Settings, kind = ButtonKind.PRIMARY,
                        focusRequester = playFocus, onFocus = onButtonFocus)
                }
                if (hero != null) SfButton(null, { nav.push(Screen.Pick) }, icon = Icons.Filled.AutoAwesome, contentDescription = "Pick something for me", onFocus = onButtonFocus)
                if (hero != null) SfButton(null, { nav.push(Screen.Calendar) }, icon = Icons.Filled.CalendarMonth, contentDescription = "Release calendar", onFocus = onButtonFocus)
            }
        }
    }
}

/** Resume a Continue Watching entry: straight from the server when possible, else via the detail page. */
internal fun resumePlayback(context: android.content.Context, nav: com.mohamedt.streamforge.ui.Navigator, p: Progress) {
    Downloads.source(p.item, p.episode)?.let {
        Player.play(context, PlaybackRequest(p.item, p.episode, it, maxOf(0L, p.position - 5000)))
        return
    }
    val client = DispatcharrRepo.playbackClient(p.item)
    val ep = p.episode
    val url = when {
        ep?.xcEpisodeId != null && client != null -> client.episodeUrl(ep.xcEpisodeId, ep.ext ?: "mp4")
        ep == null && p.item.origin.kind == "xc-movie" && client != null -> client.movieUrl(p.item.origin.id, p.item.origin.ext ?: "mp4")
        else -> null
    }
    if (url != null) {
        Player.play(context, PlaybackRequest(p.item, ep, PlaybackSource("resume", SourceKind.Direct(url), p.item.title, provider = "Server"), maxOf(0L, p.position - 5000)))
    } else {
        nav.push(Screen.Detail(p.item, autoPlay = true))
    }
}

@Composable
fun ContinueCard(p: Progress) {
    val nav = LocalNav.current
    val context = LocalContext.current
    LandscapeCard(p.item.title, p.episode?.let { "${it.code} · ${it.title}" } ?: itemMeta(p.item).take(2).joinToString(" · ").ifEmpty { null },
        p.episode?.still ?: p.item.backdrop ?: p.item.poster, p.fraction, resume = p.remainingText, item = p.item, focusId = p.key) {
        resumePlayback(context, nav, p)
    }
}

@Composable
fun UpNextCard(p: Progress, next: Boolean = false) {
    val nav = LocalNav.current
    LandscapeCard(p.item.title, p.episode?.let { if (next) "${it.code} · ${it.title}" else "After ${it.code}" }, p.item.backdrop ?: p.episode?.still ?: p.item.poster,
        badge = "UP NEXT", item = p.item, focusId = p.key) {
        nav.push(Screen.Detail(p.item))
    }
}

@Composable
fun ChannelTile(ch: Channel, now: Programme?, onFocused: (() -> Unit)? = null, onClick: () -> Unit) {
    val tv = isTv()
    val shelf = LocalShelfKey.current
    val shape = RoundedCornerShape(16.dp)
    GuideRepo.minute // The programme stays the same object, so without this its progress bar would stand still.
    Column(
        Modifier.width(if (tv) 264.dp else Dims.landscape())
            .card(onClick, shape = shape, dimUnfocused = true,
                focusKey = shelf?.let { "$it/ch${ch.id}" }, onFocus = { f -> if (f) onFocused?.invoke() })
            .background(if (tv) Palette.surfaceHigh else Palette.surface).hairline(shape),
    ) {
        Column(Modifier.height(if (tv) 112.dp.withText() else 106.dp).padding(if (tv) 16.dp else 14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelLogo(ch.icon, ch.name, if (tv) 34.dp else 32.dp)
                Spacer(Modifier.width(10.dp))
                Text(ch.name, fontWeight = FontWeight.Medium, fontSize = if (tv) 15.sp else 13.sp, color = Color.White.copy(alpha = 0.75f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                now?.let { Text(minutesLeft(it), fontSize = if (tv) 14.sp else 12.sp, color = Palette.secondary, maxLines = 1) }
            }
            Text(now?.title ?: tr("Live"), fontSize = if (tv) 18.sp else 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AiringLine(now)
    }
    LaunchedEffect(ch.id) { GuideRepo.ensure(ch) }
}
