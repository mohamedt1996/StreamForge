package com.mohamedt.streamforge.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.byteText
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.library.Downloads
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.SourceChoices
import com.mohamedt.streamforge.player.SourceGroup
import com.mohamedt.streamforge.player.SourceRules
import com.mohamedt.streamforge.player.SourceShelf
import com.mohamedt.streamforge.player.SourcesModel
import com.mohamedt.streamforge.player.addonLabel
import com.mohamedt.streamforge.player.codecLabel
import com.mohamedt.streamforge.player.extraTags
import com.mohamedt.streamforge.player.flags
import com.mohamedt.streamforge.player.languages
import com.mohamedt.streamforge.player.originLabel
import com.mohamedt.streamforge.player.pictureLabel
import com.mohamedt.streamforge.player.signature
import com.mohamedt.streamforge.player.siteLabel
import com.mohamedt.streamforge.player.soundLabel
import com.mohamedt.streamforge.player.sourceLanguages
import com.mohamedt.streamforge.torrent.StartEstimator
import com.mohamedt.streamforge.torrent.StartEstimator.Estimate.Rating
import com.mohamedt.streamforge.ui.Ambient
import com.mohamedt.streamforge.ui.Artwork
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.Pill
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isTv
import kotlinx.coroutines.delay

private val Good = Color(0xFF4ADE80)
private val Fair = Color(0xFFFACC15)
private val Poor = Color(0xFFFB923C)
private val Bad = Color(0xFFF87171)

private fun qualityColor(resolution: Int) = when {
    resolution >= 2160 -> Palette.gold
    resolution >= 1080 -> Color(0xFFB49AFA)
    resolution >= 720 -> Color(0xFF2DD4BF)
    else -> Color(0xFFB6BAC5)
}

/**
 * One source: quality at the start, then who offers it, its size and seeders, and how soon it starts.
 * The release name comes last and small; on TV it is in the details beside the list instead. [best] marks
 * the app's own pick, [note] says "Playing" or "Played last".
 */
@Composable
fun SourceRow(
    src: PlaybackSource, estimate: StartEstimator.Estimate? = null, modifier: Modifier = Modifier, best: Boolean = false, addons: List<String> = emptyList(),
    note: String? = null, focusRequester: FocusRequester? = null, onFocus: () -> Unit = {}, onOptions: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val tv = isTv()
    var focused by remember { mutableStateOf(false) }
    val lit = focused && tv
    val ink = if (lit) Palette.onFocus else Color.White
    val dim = if (lit) Palette.onFocus.copy(alpha = 0.68f) else Palette.secondary
    val shape = RoundedCornerShape(if (tv) 14.dp else 16.dp)
    Row(
        modifier.fillMaxWidth()
            .card(onClick, onLongClick = onOptions, shape = shape, focusScale = if (tv) 1.02f else 1f, border = !tv, glow = false,
                focusRequester = focusRequester, onFocus = { focused = it; if (it) onFocus() })
            .background(if (lit) Color.White else if (best) Palette.accent.copy(alpha = 0.2f) else Palette.surface)
            .then(if (lit) Modifier else if (best) Modifier.border(1.dp, Palette.accent.copy(alpha = 0.7f), shape) else Modifier.hairline(shape))
            .padding(if (tv) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QualityTile(src, lit)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (tv) 1.dp else 3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val from = if (addons.size > 1) addons.joinToString(", ") else listOfNotNull(src.addonLabel, src.siteLabel).joinToString(" · ")
                Text(from, Modifier.weight(1f), fontSize = if (tv) 16.sp else 15.sp,
                    fontWeight = FontWeight.Bold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                StartLabel(src, estimate, lit)
            }
            val extras = src.extraTags
            if (note != null || src.size != null || src.seeders != null || extras.isNotEmpty() || "CAM" in src.tags || src.flags.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(if (tv) 11.dp else 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (note != null) Pill(note, if (lit) Palette.onFocus else Palette.accent)
                    src.size?.let { Text(it.byteText(), fontSize = if (tv) 14.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, softWrap = false) }
                    src.seeders?.let { n ->
                        val c = if (lit) ink else if (n >= 50) Good else if (n >= 10) Fair else Poor
                        Fact(Icons.Filled.People, "%d".format(n), c, tr("%s seeders", n))
                    }
                    if ("CAM" in src.tags) Pill("CAM", Bad, Palette.onFocus)
                    if (extras.isNotEmpty()) Text(extras.take(3).joinToString(" · "), Modifier.weight(1f, fill = false), fontSize = if (tv) 13.sp else 12.sp,
                        fontWeight = FontWeight.Medium, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (src.flags.isNotEmpty()) Text(src.flags.joinToString(" "), fontSize = if (tv) 13.sp else 12.sp, maxLines = 1, softWrap = false)
                }
            } else if (tv) {
                Text(src.title, fontSize = 13.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!tv) Text(src.title, fontSize = 12.sp, lineHeight = 16.sp, color = dim, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
    }
}

/** Resolution, with the picture format under it. */
@Composable
private fun QualityTile(src: PlaybackSource, lit: Boolean) {
    val tv = isTv()
    val color = qualityColor(src.resolution)
    Column(
        Modifier.size(width = if (tv) 60.dp else 58.dp, height = if (tv) 44.dp else 54.dp).clip(RoundedCornerShape(12.dp))
            .background(if (lit) Palette.onFocus else color.copy(alpha = 0.16f)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        val label = src.resolutionLabel.ifEmpty { "?" }
        Text(label, style = display(if (label.length > 3) (if (tv) 15.sp else 14.sp) else (if (tv) 19.sp else 20.sp)), color = color, maxLines = 1, softWrap = false)
        src.pictureLabel?.let {
            Text(it, fontSize = if (tv) 11.sp else 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold,
                color = color.copy(alpha = 0.85f), maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun StartLabel(src: PlaybackSource, estimate: StartEstimator.Estimate?, lit: Boolean) {
    fun c(color: Color) = if (lit) Palette.onFocus else color
    when {
        estimate?.mayBuffer == true -> Fact(Icons.Filled.Warning, tr("May buffer"), c(Bad))
        src.cached || estimate?.rating == Rating.INSTANT -> Fact(Icons.Filled.Bolt, tr("Ready"), c(Good))
        estimate != null -> Fact(Icons.Filled.Schedule, "\u200E${estimate.label}",
            c(when (estimate.rating) { Rating.SLOW -> Poor; Rating.OKAY -> Fair; else -> Good }), tr("Starts in %s", estimate.label))
    }
}

@Composable
private fun Fact(icon: ImageVector, text: String, color: Color, description: String? = null) {
    val tv = isTv()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, description, tint = color, modifier = Modifier.size(if (tv) 16.dp else 15.dp))
        Text(text, fontSize = if (tv) 14.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1, softWrap = false)
    }
}

/** Grey rows while the first addons answer. */
@Composable
fun SourcePlaceholders(modifier: Modifier = Modifier, count: Int = 4) {
    val tv = isTv()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(count) { i ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.surface.copy(alpha = 0.06f - i * 0.012f)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = if (tv) 60.dp else 58.dp, height = if (tv) 44.dp else 54.dp).clip(RoundedCornerShape(12.dp)).background(Palette.surface))
                Spacer(Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(Modifier.fillMaxWidth(0.4f).height(11.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface))
                    Box(Modifier.fillMaxWidth(0.75f).height(9.dp).clip(RoundedCornerShape(5.dp)).background(Palette.surface))
                }
            }
        }
    }
}

/** What the menu shows and how it is filtered; shared by the TV and the touch layout. */
@Stable
internal class SourceMenuState(val model: SourcesModel, val accept: (PlaybackSource) -> Boolean, val playing: PlaybackSource? = null) {
    var quality by mutableStateOf<String?>(null)
    var addon by mutableStateOf<String?>(null)
    var fastest by mutableStateOf(false)
    var showWeak by mutableStateOf(false)
    var options by mutableStateOf<SourceGroup?>(null)
    var preferences by mutableStateOf(false)

    class View(val qualities: Map<String, Int>, val addons: Map<String, Int>, val shelf: SourceShelf, val hidden: Int)

    fun view(): View {
        @Suppress("UNUSED_VARIABLE") val learned = StartEstimator.version
        val hidden = SourceChoices.hidden(model.item, model.episode)
        val all = SourceRules.group(model.sorted.filter(accept))
        val shown = all.filter { it.source.signature !in hidden }
        val filtered = shown.filter { g -> (quality == null || g.source.resolutionLabel == quality) && (addon == null || addon in g.addons) }
        val ordered = if (!fastest) filtered else filtered.associateBy { it.source.id }.let { rows -> model.fastest(filtered.map { it.source }).mapNotNull { rows[it.id] } }
        val keep = setOfNotNull(playing?.signature, SourceChoices.last(model.item, model.episode)?.signature)
        return View(
            shown.filter { it.source.resolution > 0 }.sortedByDescending { it.source.resolution }.groupingBy { it.source.resolutionLabel }.eachCount(),
            shown.flatMap { it.addons }.groupingBy { it }.eachCount(),
            SourceRules.shelve(ordered, keep) { model.estimate(it) }, all.size - shown.size,
        )
    }

    fun note(src: PlaybackSource): String? = when (src.signature) {
        playing?.signature -> "Playing"
        SourceChoices.last(model.item, model.episode)?.signature -> "Played last"
        else -> null
    }
}

/**
 * Every source for a title or episode: a full page with filters and details on TV, a sheet on phones and tablets.
 * [playing] is the source on screen when the menu is opened from the player.
 */
@Composable
fun SourcesDialog(
    item: MediaItem, ep: Episode?, onDismiss: () -> Unit, accept: (PlaybackSource) -> Boolean = { true }, playing: PlaybackSource? = null,
    onDownload: ((PlaybackSource) -> Unit)? = null, onRestart: ((PlaybackSource) -> Unit)? = null, onPick: (PlaybackSource) -> Unit,
) {
    val model = remember(item.id, ep?.id) { SourcesModel(item, ep) }
    LaunchedEffect(model) { model.load() }
    val state = remember(model) { SourceMenuState(model, accept, playing) }
    if (isTv()) {
        Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) { com.mohamedt.streamforge.ui.TvText { TvSourceMenu(state, onRestart, onDownload, onPick) } }
    } else {
        SourceSheet(item, titleOf(item, ep), onDismiss) { SourceMenu(state, onRestart, onDownload, onPick) }
    }
}

private fun titleOf(item: MediaItem, ep: Episode?) = ep?.let { "${item.title} · ${it.code}" } ?: item.title

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceSheet(item: MediaItem, title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.raised, contentColor = Color.White) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(item.poster, Modifier.size(44.dp, 64.dp).clip(RoundedCornerShape(8.dp)), label = item.title)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(tr("Choose a source"), style = display(22.sp))
                Text(title, fontSize = 14.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        content()
    }
}

/** The rows of the list, the same on touch and TV. */
private fun LazyListScope.sourceRows(state: SourceMenuState, view: SourceMenuState.View, first: FocusRequester?, onFocus: (SourceGroup) -> Unit, onPick: (PlaybackSource) -> Unit) {
    val good = view.shelf.good
    if (state.model.loading) item(key = "waiting") {
        val tv = isTv()
        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Palette.accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(tr("Still searching…"), color = Palette.secondary, fontSize = if (tv) 15.sp else 13.sp)
        }
    }
    if (good.isEmpty()) item(key = "empty") {
        if (state.model.loading) SourcePlaceholders()
        else Text(tr("No sources found. Add stream addons in Settings."), color = Palette.secondary, fontSize = if (isTv()) 18.sp else 14.sp)
    }
    fun row(g: SourceGroup, best: Boolean) = item(key = g.source.id) {
        SourceRow(g.source, state.model.estimate(g.source), best = best, addons = g.addons, note = state.note(g.source), focusRequester = if (best) first else null,
            onFocus = { onFocus(g) }, onOptions = { state.options = g }) { onPick(g.source) }
    }
    good.forEachIndexed { i, g ->
        if (i == 0) item(key = "head") { MenuHeading(if (state.fastest) "Fastest start" else "Best match") }
        else if (i == 1) item(key = "more") { if (!isTv()) MenuHeading("More sources") }
        row(g, i == 0)
    }
    if (view.shelf.weak.isNotEmpty()) {
        item(key = "weak") {
            MenuAction(if (state.showWeak) tr("Show fewer") else tr("Show %s more that may stall", view.shelf.weak.size)) { state.showWeak = !state.showWeak }
        }
        if (state.showWeak) view.shelf.weak.forEach { row(it, false) }
    }
    if (view.hidden > 0) item(key = "hidden") {
        MenuAction(tr("Show %s hidden", view.hidden)) { SourceChoices.showHidden(state.model.item, state.model.episode) }
    }
}

/** Phones and tablets: filters above the list. */
@Composable
internal fun SourceMenu(state: SourceMenuState, onRestart: ((PlaybackSource) -> Unit)?, onDownload: ((PlaybackSource) -> Unit)?, onPick: (PlaybackSource) -> Unit) {
    val view = state.view()
    LazyRow(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
        item(key = "fastest") { Chip("Fastest start", state.fastest) { state.fastest = !state.fastest } }
        if (view.qualities.size > 1) view.qualities.forEach { (q, n) -> item(key = "q-$q") { Chip("$q  $n", state.quality == q) { state.quality = if (state.quality == q) null else q } } }
        if (view.addons.size > 1) view.addons.forEach { (a, n) -> item(key = "a-$a") { Chip("$a  $n", state.addon == a) { state.addon = if (state.addon == a) null else a } } }
        item(key = "preferences") { Chip("Preferences", false) { state.preferences = true } }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp)) {
        sourceRows(state, view, null, {}, onPick)
    }
    SourceMenuDialogs(state, onRestart, onDownload, onPick)
}

/** TV: filters on the left, the list in the middle, everything about the focused source on the right. */
@Composable
internal fun TvSourceMenu(state: SourceMenuState, onRestart: ((PlaybackSource) -> Unit)?, onDownload: ((PlaybackSource) -> Unit)?, onPick: (PlaybackSource) -> Unit) {
    val item = state.model.item
    val view = state.view()
    val best = view.shelf.good.firstOrNull()
    val filters = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    var focused by remember { mutableStateOf<SourceGroup?>(null) }
    var moved by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) moved = true; false }) {
        Ambient(item.backdrop ?: item.poster, Modifier.fillMaxSize(), 0.4f)
        Row(Modifier.fillMaxSize().padding(horizontal = Dims.gutter()), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.width(184.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = Dims.overscanY).focusGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tr("Choose a source"), style = display(24.sp))
                Text(titleOf(item, state.model.episode), fontSize = 14.sp, color = Palette.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Filter("All sources", null, state.quality == null && state.addon == null, filters) { state.quality = null; state.addon = null }
                if (view.qualities.size > 1) view.qualities.forEach { (q, n) -> Filter(q, n, state.quality == q) { state.quality = if (state.quality == q) null else q } }
                if (view.addons.size > 1) {
                    Spacer(Modifier.height(8.dp))
                    view.addons.forEach { (a, n) -> Filter(a, n, state.addon == a) { state.addon = if (state.addon == a) null else a } }
                }
                Spacer(Modifier.height(8.dp))
                Filter("Fastest start", null, state.fastest) { state.fastest = !state.fastest }
                Filter("Preferences", null, false) { state.preferences = true }
            }
            LazyColumn(Modifier.weight(1f).fillMaxHeight().focusGroup(), verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = Dims.overscanY, bottom = Dims.overscanY)) {
                sourceRows(state, view, first, { focused = it }, onPick)
            }
            Column(Modifier.width(232.dp).fillMaxHeight().padding(vertical = Dims.overscanY)) {
                val shown = focused?.let { f -> (view.shelf.good + view.shelf.weak).firstOrNull { it.source.id == f.source.id } } ?: best
                if (shown != null) SourceDetails(shown, state.model.estimate(shown.source), Modifier.fillMaxWidth())
            }
        }
    }
    // OK plays the best match at once: focus follows it while sources come in, until the remote is used.
    InitialFocus(filters, always = true)
    LaunchedEffect(best?.source?.id) {
        if (best == null || moved) return@LaunchedEffect
        delay(120)
        if (!moved) runCatching { first.requestFocus() }
    }
    SourceMenuDialogs(state, onRestart, onDownload, onPick)
}

@Composable
private fun Filter(text: String, count: Int?, selected: Boolean, focusRequester: FocusRequester? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().card(onClick, shape = RoundedCornerShape(10.dp), focusScale = 1.02f, border = false, glow = false, focusRequester = focusRequester, onFocus = { focused = it })
            .background(if (focused) Color.White else if (selected) Palette.accent.copy(alpha = 0.55f) else Color.Transparent).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr(text), Modifier.weight(1f), fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (focused) Palette.onFocus else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (count != null) Text("%d".format(count), fontSize = 14.sp, color = if (focused) Palette.onFocus.copy(alpha = 0.68f) else Palette.secondary)
    }
}

/** Everything known about one source, in words. */
@Composable
private fun SourceDetails(group: SourceGroup, estimate: StartEstimator.Estimate?, modifier: Modifier = Modifier) {
    val src = group.source
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.clip(shape).background(Palette.surface).hairline(shape).padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(src.filename ?: src.title, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 5, overflow = TextOverflow.Ellipsis)
        sourceFacts(group).forEach { (name, value) ->
            Column {
                Text(tr(name), fontSize = 12.sp, lineHeight = 15.sp, color = Palette.secondary)
                Text(value, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (estimate != null) {
            val color = if (estimate.mayBuffer) Bad else Good
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(tr("Speed"), fontSize = 12.sp, lineHeight = 15.sp, color = Palette.secondary)
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Palette.surfaceHigh)) {
                    // Full bar: exactly the speed the file needs, or more.
                    Box(Modifier.fillMaxWidth((estimate.expectedSpeed / maxOf(estimate.bitrate, 1.0)).toFloat().coerceIn(0.04f, 1f)).fillMaxHeight().background(color))
                }
                Text(tr("Needs %s/s, about %s/s expected", estimate.bitrate.toLong().byteText(), estimate.expectedSpeed.toLong().byteText())
                    .replace("/s", "/\u2060s"),
                    fontSize = 13.sp, lineHeight = 17.sp, color = color)
            }
        }
    }
}

private fun sourceFacts(group: SourceGroup): List<Pair<String, String>> {
    val src = group.source
    val here = java.util.Locale.getDefault()
    return listOfNotNull(
        src.languages.takeIf { it.isNotEmpty() }?.let { codes -> "Languages" to codes.joinToString(", ") { java.util.Locale(it).getDisplayLanguage(here) } },
        listOfNotNull(src.originLabel, src.codecLabel, src.pictureLabel?.let { if (it == "DV") "Dolby Vision" else it }).takeIf { it.isNotEmpty() }?.let { "Picture" to it.joinToString(" · ") },
        src.soundLabel?.let { "Sound" to it },
        "Offered by" to (group.addons + listOfNotNull(src.siteLabel)).joinToString(", "),
    )
}

/** A long press (or holding OK) on a source, and the preferences. */
@Composable
private fun SourceMenuDialogs(state: SourceMenuState, onRestart: ((PlaybackSource) -> Unit)?, onDownload: ((PlaybackSource) -> Unit)?, onPick: (PlaybackSource) -> Unit) {
    state.options?.let { g ->
        val src = g.source
        val close = { state.options = null }
        val first = remember { FocusRequester() }
        SfDialog(listOf(src.resolutionLabel, g.addons.first()).filter { it.isNotEmpty() }.joinToString(" · "), close, subtitle = src.filename ?: src.title) {
            SfListRow(tr("Play"), { close(); onPick(src) }, focusRequester = first)
            if (onRestart != null) SfListRow(tr("Play from the start"), { close(); onRestart(src) })
            if (onDownload != null && Downloads.supported && Downloads.canDownload(src)) SfListRow(tr("Download"), { close(); onDownload(src) })
            SfListRow(tr("Hide this source"), { close(); SourceChoices.hide(state.model.item, state.model.episode, src) })
            if (!isTv()) sourceFacts(g).forEach { (name, value) -> Text("${tr(name)}: $value", fontSize = 13.sp, color = Palette.secondary, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) }
            if (isTv()) InitialFocus(first, always = true)
        }
    }
    if (state.preferences) SfDialog(tr("Preferences"), { state.preferences = false }, subtitle = tr("The best match follows these.")) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) { SourcePreferenceChoices() }
    }
}

/** Also in Settings. */
@Composable
internal fun SourcePreferenceChoices() {
    val p = SourceChoices.preferences
    val here = java.util.Locale.getDefault()
    Choice("Favourite quality", listOf(0 to "Best available", 2160 to "4K", 1080 to "1080p", 720 to "720p"), p.quality) { v -> SourceChoices.update { it.copy(quality = v) } }
    Choice("Largest file", listOf(0 to "No limit", 2 to "2 GB", 5 to "5 GB", 10 to "10 GB", 20 to "20 GB", 40 to "40 GB"), p.maxSizeGb) { v -> SourceChoices.update { it.copy(maxSizeGb = v) } }
    Choice("Language", listOf("" to "Any") + sourceLanguages.map { it to java.util.Locale(it).getDisplayLanguage(here).replaceFirstChar(Char::uppercase) }, p.language) { v ->
        SourceChoices.update { it.copy(language = v) }
    }
}

@Composable
private fun MenuAction(text: String, onClick: () -> Unit) {
    val tv = isTv()
    var focused by remember { mutableStateOf(false) }
    val lit = focused && tv
    Text(text, fontSize = if (tv) 15.sp else 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, color = if (lit) Palette.onFocus else Color.White,
        modifier = Modifier.fillMaxWidth().card(onClick, shape = RoundedCornerShape(14.dp), focusScale = if (tv) 1.02f else 1f, border = !tv, glow = false, onFocus = { focused = it })
            .background(if (lit) Color.White else Palette.surfaceHigh).padding(vertical = if (tv) 10.dp else 13.dp))
}

@Composable
private fun MenuHeading(text: String) {
    val tv = isTv()
    Text(tr(text), fontSize = if (tv) 14.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary, modifier = Modifier.padding(top = if (tv) 0.dp else 6.dp, start = 2.dp))
}
