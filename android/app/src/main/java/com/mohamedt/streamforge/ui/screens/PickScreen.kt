package com.mohamedt.streamforge.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.Pick
import com.mohamedt.streamforge.library.PickFrom
import com.mohamedt.streamforge.library.PickKind
import com.mohamedt.streamforge.library.PickMood
import com.mohamedt.streamforge.library.PickTime
import com.mohamedt.streamforge.library.PickWish
import com.mohamedt.streamforge.library.Picker
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.library.forProfile
import com.mohamedt.streamforge.metadata.Metadata
import com.mohamedt.streamforge.metadata.Tmdb
import com.mohamedt.streamforge.metadata.Trakt
import com.mohamedt.streamforge.ui.Ambient
import com.mohamedt.streamforge.ui.ButtonKind
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.LocalNav
import com.mohamedt.streamforge.ui.LocalTopInset
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.SfButton
import com.mohamedt.streamforge.ui.TitleArt
import com.mohamedt.streamforge.ui.fadeBottom
import com.mohamedt.streamforge.ui.fadeStart
import com.mohamedt.streamforge.ui.isTv
import com.mohamedt.streamforge.ui.isWide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Kept outside the page, so coming back from a title shows the same suggestion. */
internal object PickState {
    var wish by mutableStateOf(PickWish())
        private set
    var pick by mutableStateOf<Pick?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    private var profile: String? = null
    private val shown = HashSet<String>()

    suspend fun change(w: PickWish) {
        wish = w
        next()
    }

    suspend fun open() {
        if (profile != Profiles.activeId) { profile = Profiles.activeId; pick = null; shown.clear() }
        if (pick == null) next()
    }

    suspend fun next() {
        busy = true
        try {
            pick = find() ?: run {
                // Everything that fits was shown once: start over.
                shown.clear()
                find()
            }
        } finally {
            busy = false
        }
    }

    private suspend fun find(): Pick? {
        val w = wish
        val pool = pool(w)
        val seen = Library.continueWatching.map { it.item } + Library.watchedItems
        val taste = Picker.taste(seen)
        val done = seen.flatMapTo(HashSet()) { Picker.keys(it) }
        // Lengths are often unknown until the details are loaded, so a few titles may have to be looked at.
        repeat(6) {
            val found = withContext(Dispatchers.Default) { Picker.choose(pool, w, taste, done + shown) } ?: return null
            shown += Picker.keys(found.item)
            val d = try {
                withTimeoutOrNull(8_000) { Metadata.details(found.item) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val item = d?.item ?: found.item
            val minutes = if (item.type == MediaType.SERIES) d?.episodes?.values?.flatten()?.mapNotNull { it.runtimeMinutes }?.filter { it > 0 }?.sorted()?.let { it.getOrNull(it.size / 2) }
                else item.runtimeMinutes
            if (Picker.fitsTime(minutes, w.time)) return found.copy(item = item.copy(id = found.item.id, runtimeMinutes = minutes))
        }
        return null
    }

    private suspend fun pool(w: PickWish): Map<PickFrom, List<MediaItem>> = coroutineScope {
        val page = Random.nextInt(1, 6)
        val found = w.kind.types.map { type ->
            async {
                if (!Tmdb.configured) return@async emptyList()
                // A narrow wish may not have that many pages.
                runCatching { Tmdb.discover(type, if (type == MediaType.SERIES) w.mood.seriesIds else w.mood.movieIds, w.time.max, page).ifEmpty { Tmdb.discover(type, if (type == MediaType.SERIES) w.mood.seriesIds else w.mood.movieIds, w.time.max, 1) } }
                    .getOrElse { if (it is CancellationException) throw it; emptyList() }
            }
        }.flatMap { it.await() }
        mapOf(
            PickFrom.LIST to (Library.favorites + Trakt.watchlist).forProfile(),
            PickFrom.SERVER to (DispatcharrRepo.topMovies + DispatcharrRepo.topSeries + DispatcharrRepo.recentMovies + DispatcharrRepo.recentSeries).forProfile(),
            PickFrom.POPULAR to (found + HomeData.trendingMovies + HomeData.trendingSeries + HomeData.catalogs.flatMap { it.second }).forProfile(),
        )
    }
}

/** "Pick something for me": one suggestion at a time, by mood and by how much time there is. */
@Composable
fun PickScreen() {
    val nav = LocalNav.current
    val tv = isTv()
    val state = PickState
    val pick = state.pick
    val first = remember { FocusRequester() }
    var again by remember { mutableIntStateOf(0) }
    var wanted by remember { mutableStateOf(state.wish) }
    LaunchedEffect(again, wanted) {
        when {
            wanted != state.wish -> state.change(wanted)
            again > 0 -> state.next()
            else -> state.open()
        }
    }
    InitialFocus(first, key = pick != null)

    Box(Modifier.fillMaxSize()) {
        val art = pick?.item?.let { it.backdrop ?: it.poster }
        Ambient(art, Modifier.fillMaxSize(), strength = 0.5f)
        if (tv || isWide()) {
            Artwork(art, Modifier.align(Alignment.TopEnd).fillMaxWidth(0.72f).fillMaxHeight(0.86f), side = true)
            Column(Modifier.fillMaxSize().padding(top = if (tv) Dims.overscanY + 8.dp else LocalTopInset.current + 60.dp)) {
                PageTitle("Pick something for me", Modifier.padding(horizontal = Dims.gutter()))
                Spacer(Modifier.height(if (tv) 14.dp else 18.dp))
                Wishes(wanted) { wanted = it }
                Spacer(Modifier.weight(1f))
                Suggestion(pick, state.busy, first, { again++ }, { nav.push(it) }, Modifier.padding(horizontal = Dims.gutter()).fillMaxWidth(if (tv) 0.6f else 0.66f))
                Spacer(Modifier.height(if (tv) Dims.overscanY + 22.dp else 40.dp))
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Box {
                    Artwork(art, Modifier.fillMaxWidth().height(360.dp), side = false)
                    Column(Modifier.padding(top = LocalTopInset.current + 48.dp)) {
                        Spacer(Modifier.height(150.dp))
                        Suggestion(pick, state.busy, first, { again++ }, { nav.push(it) }, Modifier.padding(horizontal = Dims.gutter()).fillMaxWidth())
                    }
                }
                Spacer(Modifier.height(26.dp))
                Wishes(wanted) { wanted = it }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
}

@Composable
private fun Artwork(url: String?, modifier: Modifier, side: Boolean) {
    Crossfade(url, modifier, animationSpec = tween(350), label = "pick-art") { u ->
        if (u != null) Box((if (side) Modifier.fadeStart() else Modifier).fillMaxSize().fadeBottom(if (side) 0.45f else 0.35f)) {
            AsyncImage(u, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            // The choices stand on the upper part of a wide picture, the text on the lower part of a phone's.
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                if (side) listOf(Color.Black.copy(alpha = 0.72f), Color.Black.copy(alpha = 0.5f), Color.Transparent)
                else listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)))))
        }
    }
}

@Composable
private fun Wishes(w: PickWish, onChange: (PickWish) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(if (isTv()) 2.dp else 10.dp)) {
        // A TV is wide and not tall: the two short rows share a line.
        if (isTv()) Row {
            WishRow(PickKind.entries, w.kind, { it.title }) { onChange(w.copy(kind = it)) }
            WishRow(PickTime.entries, w.time, { it.title }, start = 8.dp) { onChange(w.copy(time = it)) }
        } else WishRow(PickKind.entries, w.kind, { it.title }) { onChange(w.copy(kind = it)) }
        WishRow(PickMood.entries, w.mood, { it.title }) { onChange(w.copy(mood = it)) }
        if (!isTv()) WishRow(PickTime.entries, w.time, { it.title }) { onChange(w.copy(time = it)) }
    }
}

@Composable
private fun <T> WishRow(options: List<T>, chosen: T, title: (T) -> String, start: Dp = Dims.gutter(), onPick: (T) -> Unit) {
    LazyRow(contentPadding = PaddingValues(start = start, end = Dims.gutter(), top = if (isTv()) 5.dp else 0.dp, bottom = if (isTv()) 5.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(if (isTv()) 12.dp else 8.dp)) {
        items(options) { o -> Chip(title(o), o == chosen) { onPick(o) } }
    }
}

@Composable
private fun Suggestion(pick: Pick?, busy: Boolean, first: FocusRequester, onNext: () -> Unit, open: (Screen) -> Unit, modifier: Modifier) {
    val tv = isTv()
    Column(modifier) {
        if (pick == null) {
            if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(26.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(14.dp))
                Text(tr("Looking for something good…"), color = Palette.secondary, fontSize = if (tv) 18.sp else 15.sp)
            } else {
                Text(tr("Nothing fits that"), fontSize = if (tv) 26.sp else 21.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(tr("Try another mood or length."), color = Palette.secondary, fontSize = if (tv) 18.sp else 15.sp)
                Spacer(Modifier.height(16.dp))
                SfButton("Try again", onNext, icon = Icons.Filled.Refresh, focusRequester = first)
            }
            return@Column
        }
        val item = pick.item
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, tint = Palette.accent, modifier = Modifier.size(if (tv) 20.dp else 16.dp))
                Spacer(Modifier.width(8.dp))
                Text(pick.reason, fontSize = if (tv) 17.sp else 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(if (tv) 12.dp else 8.dp))
            TitleArt(item.title, item.logo, if (tv) 42.sp else 32.sp, if (tv) 400.dp else 300.dp, if (tv) 88.dp else 76.dp)
            Spacer(Modifier.height(if (tv) 12.dp else 8.dp))
            Text((listOf(tr(if (item.type == MediaType.SERIES) "Series" else "Movie")) + itemMeta(item)).joinToString("  ·  "),
                fontSize = if (tv) 17.sp else 14.sp, color = Palette.secondary, maxLines = if (tv) 1 else 2, overflow = TextOverflow.Ellipsis)
            item.overview?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, fontSize = if (tv) 18.sp else 15.sp, lineHeight = if (tv) 25.sp else 22.sp, color = Color.White.copy(alpha = 0.86f), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 640.dp))
            }
        }
        Spacer(Modifier.height(if (tv) 18.dp else 16.dp))
        if (tv || isWide()) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SfButton("Play", { open(Screen.Detail(item, autoPlay = true)) }, icon = Icons.Filled.PlayArrow, kind = ButtonKind.PRIMARY, focusRequester = first)
            SfButton("Another one", onNext, icon = Icons.Filled.Refresh, enabled = tv || !busy)
            SfButton("More info", { open(Screen.Detail(item)) }, icon = Icons.Filled.Info)
        } else {
            SfButton("Play", { open(Screen.Detail(item, autoPlay = true)) }, Modifier.fillMaxWidth(), icon = Icons.Filled.PlayArrow, kind = ButtonKind.PRIMARY)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SfButton("Another one", onNext, Modifier.weight(1f), icon = Icons.Filled.Refresh, enabled = !busy)
                SfButton("More info", { open(Screen.Detail(item)) }, Modifier.weight(1f), icon = Icons.Filled.Info)
            }
        }
    }
}
