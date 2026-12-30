package com.mohamedt.streamforge.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.ChannelFacet
import com.mohamedt.streamforge.dispatcharr.ChannelFilter
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.isTv

/** Coming back from the guide or the player keeps the filter. */
val ChannelFilterSaver: Saver<ChannelFilter, Any> = listSaver(
    { f -> listOf(f.query) + ChannelFacet.entries.map { f.picks[it] ?: "" } },
    { l -> ChannelFilter(l[0], ChannelFacet.entries.mapIndexedNotNull { i, f -> l[i + 1].takeIf { it.isNotEmpty() }?.let { f to it } }.toMap()) },
)

fun channelCount(n: Int): String = tr(if (n == 1) "1 channel" else "%s channels", n)

/** Narrows Live TV by check result, country, language and quality, as far as the [channels] of the chosen group say them. */
@Composable
fun ChannelFilterDialog(filter: ChannelFilter, channels: List<Channel>, onChange: (ChannelFilter) -> Unit, onDismiss: () -> Unit) {
    val tv = isTv()
    var open by remember { mutableStateOf<ChannelFacet?>(null) }
    var last by remember { mutableStateOf<ChannelFacet?>(null) }
    val facet = open
    val count = remember(filter, channels) { filter.apply(channels).size }
    // Back on the remote goes up one step.
    SfDialog(tr(facet?.title ?: "Filter channels"), { if (tv && facet != null) open = null else onDismiss() }, subtitle = channelCount(count)) {
        val focus = remember(facet) { FocusRequester() }
        if (facet == null) {
            val facets = remember(filter, channels) { filter.facets(channels) }
            LazyColumn {
                items(facets, key = { it }) { f ->
                    SfListRow(tr(f.title), { last = f; open = f }, trailing = filter.picks[f]?.let { f.name(it) } ?: tr("Any"),
                        focusRequester = if (f == (last ?: facets.first())) focus else null)
                }
                if (facets.isEmpty()) item { Note(tr("These channels don't say their country, language or quality.")) }
                if (filter.picks.isNotEmpty()) item { SfListRow(tr("Clear filters"), { onChange(ChannelFilter(filter.query)); onDismiss() }) }
                if (ChannelFacet.STATE in facets) item { Note(tr("From the last check on your sync server. A channel that refused your server may still play here.")) }
            }
        } else {
            val picked = filter.picks[facet]
            val options = remember(facet) { filter.options(facet, channels) }
            LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = (options.indexOfFirst { it.value == picked } - 1).coerceAtLeast(0))) {
                item { SfListRow(tr("Any"), { onChange(filter.pick(facet, null)); open = null }, selected = picked == null, focusRequester = if (picked == null) focus else null) }
                items(options, key = { it.value }) { o ->
                    SfListRow(facet.name(o.value), { onChange(filter.pick(facet, o.value)); open = null }, selected = o.value == picked, trailing = "${o.count}",
                        focusRequester = if (o.value == picked) focus else null)
                }
            }
        }
        InitialFocus(focus, key = facet, always = true)
    }
}

@Composable
private fun Note(text: String) {
    val tv = isTv()
    Text(text, fontSize = if (tv) 15.sp else 12.sp, lineHeight = if (tv) 21.sp else 17.sp, color = Palette.secondary,
        modifier = Modifier.padding(horizontal = if (tv) 18.dp else 10.dp, vertical = 12.dp))
}
