package com.mohamedt.streamforge.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.byteText
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.SourcesModel
import com.mohamedt.streamforge.player.addonLabel
import com.mohamedt.streamforge.player.extraTags
import com.mohamedt.streamforge.player.flags
import com.mohamedt.streamforge.player.pictureLabel
import com.mohamedt.streamforge.player.siteLabel
import com.mohamedt.streamforge.torrent.StartEstimator
import com.mohamedt.streamforge.torrent.StartEstimator.Estimate.Rating
import com.mohamedt.streamforge.ui.Artwork
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.Pill
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isTv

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
 * The release name comes last and small. [best] marks the app's own pick.
 */
@Composable
fun SourceRow(src: PlaybackSource, estimate: StartEstimator.Estimate? = null, modifier: Modifier = Modifier, best: Boolean = false, onClick: () -> Unit) {
    val tv = isTv()
    var focused by remember { mutableStateOf(false) }
    val lit = focused && tv
    val ink = if (lit) Palette.onFocus else Color.White
    val dim = if (lit) Palette.onFocus.copy(alpha = 0.68f) else Palette.secondary
    val shape = RoundedCornerShape(if (tv) 14.dp else 16.dp)
    Row(
        modifier.fillMaxWidth()
            .card(onClick, shape = shape, focusScale = if (tv) 1.02f else 1f, border = !tv, glow = false, onFocus = { focused = it })
            .background(if (lit) Color.White else if (best) Palette.accent.copy(alpha = 0.2f) else Palette.surface)
            .then(if (lit) Modifier else if (best) Modifier.border(1.dp, Palette.accent.copy(alpha = 0.7f), shape) else Modifier.hairline(shape))
            .padding(if (tv) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QualityTile(src, lit)
        Spacer(Modifier.width(if (tv) 16.dp else 12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (tv) 2.dp else 3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(listOfNotNull(src.addonLabel, src.siteLabel).joinToString(" · "), Modifier.weight(1f), fontSize = if (tv) 18.sp else 15.sp,
                    fontWeight = FontWeight.Bold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                StartLabel(src, estimate, lit)
            }
            val extras = src.extraTags
            if (src.size != null || src.seeders != null || extras.isNotEmpty() || "CAM" in src.tags || src.flags.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(if (tv) 12.dp else 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    src.size?.let { Text(it.byteText(), fontSize = if (tv) 16.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, softWrap = false) }
                    src.seeders?.let { n ->
                        val c = if (lit) ink else if (n >= 50) Good else if (n >= 10) Fair else Poor
                        Fact(Icons.Filled.People, "%d".format(n), c, tr("%s seeders", n))
                    }
                    if ("CAM" in src.tags) Pill("CAM", Bad, Palette.onFocus)
                    if (extras.isNotEmpty()) Text(extras.take(3).joinToString(" · "), Modifier.weight(1f, fill = false), fontSize = if (tv) 15.sp else 12.sp,
                        fontWeight = FontWeight.Medium, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (src.flags.isNotEmpty()) Text(src.flags.joinToString(" "), fontSize = if (tv) 15.sp else 12.sp, maxLines = 1, softWrap = false)
                }
            }
            Text(src.title, fontSize = if (tv) 14.sp else 12.sp, lineHeight = if (tv) 18.sp else 16.sp, color = dim, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
    }
}

/** Resolution, with the picture format under it. */
@Composable
private fun QualityTile(src: PlaybackSource, lit: Boolean) {
    val tv = isTv()
    val color = qualityColor(src.resolution)
    Column(
        Modifier.size(width = if (tv) 68.dp else 58.dp, height = 54.dp).clip(RoundedCornerShape(12.dp))
            .background(if (lit) Palette.onFocus else color.copy(alpha = 0.16f)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        val label = src.resolutionLabel.ifEmpty { "?" }
        Text(label, style = display(if (label.length > 3) (if (tv) 18.sp else 14.sp) else (if (tv) 24.sp else 20.sp)), color = color, maxLines = 1, softWrap = false)
        src.pictureLabel?.let {
            Text(it, fontSize = if (tv) 12.sp else 10.sp, lineHeight = if (tv) 15.sp else 13.sp, fontWeight = FontWeight.Bold,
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
        Icon(icon, description, tint = color, modifier = Modifier.size(if (tv) 18.dp else 15.dp))
        Text(text, fontSize = if (tv) 16.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1, softWrap = false)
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
                Box(Modifier.size(width = if (tv) 68.dp else 58.dp, height = 54.dp).clip(RoundedCornerShape(12.dp)).background(Palette.surface))
                Spacer(Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(Modifier.fillMaxWidth(0.4f).height(11.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface))
                    Box(Modifier.fillMaxWidth(0.75f).height(9.dp).clip(RoundedCornerShape(5.dp)).background(Palette.surface))
                }
            }
        }
    }
}

/** Every source for a title or episode: a side panel with large rows on TV, a sheet on phones and tablets. */
@Composable
fun SourcesDialog(item: MediaItem, ep: Episode?, onDismiss: () -> Unit, accept: (PlaybackSource) -> Boolean = { true }, onPick: (PlaybackSource) -> Unit) {
    val model = remember(item.id, ep?.id) { SourcesModel(item, ep) }
    LaunchedEffect(model) { model.load() }
    val title = ep?.let { "${item.title} · ${it.code}" } ?: item.title
    if (isTv()) SfDialog(tr("Choose a source"), onDismiss, subtitle = title, tvWidth = 0.6f) { SourceMenu(model, accept, onPick) }
    else SourceSheet(item, title, onDismiss) { SourceMenu(model, accept, onPick) }
}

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

/** The filters and the list itself. */
@Composable
internal fun SourceMenu(model: SourcesModel, accept: (PlaybackSource) -> Boolean, onPick: (PlaybackSource) -> Unit) {
    val tv = isTv()
    val side = if (tv) 0.dp else 16.dp
    var quality by remember(model) { mutableStateOf<String?>(null) }
    var addon by remember(model) { mutableStateOf<String?>(null) }
    var fastest by remember { mutableStateOf(false) }
    @Suppress("UNUSED_VARIABLE") val learned = StartEstimator.version
    val usable = model.sorted.filter(accept)
    val qualities = usable.filter { it.resolution > 0 }.sortedByDescending { it.resolution }.groupingBy { it.resolutionLabel }.eachCount()
    val addons = usable.groupingBy { it.addonLabel }.eachCount()
    val filtered = usable.filter { (quality == null || it.resolutionLabel == quality) && (addon == null || it.addonLabel == addon) }
    val list = if (fastest) model.fastest(filtered) else filtered
    val first = remember { FocusRequester() }

    // Filters stay above the scrolling list.
    LazyRow(Modifier.padding(bottom = if (tv) 10.dp else 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = side, vertical = if (tv) 6.dp else 0.dp)) {
        item(key = "fastest") { Chip("Fastest start", fastest, focusRequester = if (tv) first else null) { fastest = !fastest } }
        if (qualities.size > 1) qualities.forEach { (q, n) -> item(key = "q-$q") { Chip("$q  $n", quality == q) { quality = if (quality == q) null else q } } }
        if (addons.size > 1) addons.forEach { (a, n) -> item(key = "a-$a") { Chip("$a  $n", addon == a) { addon = if (addon == a) null else a } } }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(start = side + if (tv) 6.dp else 0.dp, end = side + if (tv) 6.dp else 0.dp, top = 4.dp, bottom = 28.dp)) {
        if (model.loading) item(key = "waiting") {
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Palette.accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(tr("Still searching…"), color = Palette.secondary, fontSize = if (tv) 16.sp else 13.sp)
            }
        }
        if (list.isEmpty()) item(key = "empty") {
            if (model.loading) SourcePlaceholders()
            else Text(tr("No sources found. Add stream addons in Settings."), color = Palette.secondary, fontSize = if (tv) 18.sp else 14.sp)
        }
        list.forEachIndexed { i, src ->
            if (i == 0 || i == 1 && !tv) item(key = "head-$i") { MenuHeading(if (i == 1) "More sources" else if (fastest) "Fastest start" else "Best match") }
            item(key = src.id) { SourceRow(src, model.estimate(src), best = i == 0) { onPick(src) } }
        }
    }
    // Inside the panel's own window, so the request reaches it.
    if (tv) InitialFocus(first, always = true)
}

@Composable
private fun MenuHeading(text: String) {
    val tv = isTv()
    Text(tr(text), fontSize = if (tv) 16.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary, modifier = Modifier.padding(top = if (tv) 0.dp else 6.dp, start = 2.dp))
}
