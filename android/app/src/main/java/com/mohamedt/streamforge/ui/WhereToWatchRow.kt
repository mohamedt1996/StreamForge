package com.mohamedt.streamforge.ui

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.metadata.StreamingApp
import com.mohamedt.streamforge.metadata.WatchOffer
import com.mohamedt.streamforge.metadata.WhereToWatch
import com.mohamedt.streamforge.sync.ServerSync
import kotlinx.serialization.json.JsonObject
import java.util.Locale

private sealed interface Tile {
    data class Service(val offer: WatchOffer) : Tile
    data object TitlePage : Tile
    data object TvSearch : Tile
    data object Country : Tile
}

/** "Where to watch" on the details page: the streaming services that have the title in the viewer's country. */
@Composable
fun WhereToWatchRow(item: MediaItem) {
    // Other apps don't know this app's kids mode.
    if (Profiles.kidsMode) return
    val context = LocalContext.current
    var results by remember(item.id) { mutableStateOf<JsonObject?>(null) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(item.id, item.tmdbId) { results = WhereToWatch.find(item) }
    val found = results ?: return
    val country = WhereToWatch.country
    val name = WhereToWatch.countryName(country)
    val listing = remember(found, country) { WhereToWatch.listing(found, country) }
    if (listing.offers.isEmpty()) {
        // Not "isn't streaming": JustWatch doesn't follow every service.
        Column(Modifier.padding(vertical = if (isTv()) 6.dp else 14.dp)) { SectionHeader("Where to watch", tr("JustWatch lists no service in %s", name)) }
        return
    }
    val tiles = buildList {
        listing.offers.forEach { add(Tile.Service(it)) }
        if (!isTv() && listing.page != null) add(Tile.TitlePage)
        if (isTv() && remember { tvSearch(context, "") != null }) add(Tile.TvSearch)
        add(Tile.Country)
    }
    Shelf("Where to watch", tiles, subtitle = tr("%s · data from JustWatch", name), rowKey = "where-to-watch") { tile ->
        when (tile) {
            is Tile.Service -> ServiceTile(tile.offer.name, tile.offer.kinds.joinToString(" · ") { tr(it.label) }, "${tile.offer.providerId}", tile.offer.logo) {
                openService(context, tile.offer, item.title, country, listing.page)
            }
            Tile.TitlePage -> ServiceTile(tr("Links to the title"), "TMDB", "page", icon = Icons.Filled.Link) { view(context, listing.page!!) }
            Tile.TvSearch -> ServiceTile(tr("Search this TV"), item.title, "search", icon = Icons.Filled.Search) {
                tvSearch(context, item.title)?.let { runCatching { context.startActivity(it) } }
            }
            Tile.Country -> ServiceTile(name, tr("Change country"), "country", icon = Icons.Filled.Public) { picking = true }
        }
    }
    if (picking) CountryDialog { picking = false }
}

@Composable
private fun ServiceTile(name: String, caption: String, key: String, logo: String? = null, icon: ImageVector? = null, onClick: () -> Unit) {
    val tv = isTv()
    val shape = RoundedCornerShape(if (tv) 16.dp else 14.dp)
    Row(
        Modifier.card(onClick, shape = shape, focusKey = if (tv) "where-to-watch/$key" else null).background(Palette.surfaceHigh)
            .padding(if (tv) 12.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(if (tv) 52.dp else 44.dp).clip(RoundedCornerShape(10.dp)).background(Palette.surface), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, tint = Color.White.copy(alpha = 0.8f))
            else AsyncImage(model = logo, contentDescription = null, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(if (tv) 14.dp else 10.dp))
        Column(Modifier.widthIn(max = if (tv) 220.dp else 170.dp).padding(end = 6.dp)) {
            Text(name, fontSize = if (tv) 17.sp else 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, fontSize = if (tv) 14.sp else 12.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The country for "Where to watch", in Settings. */
@Composable
fun StreamingCountrySetting() {
    var picking by remember { mutableStateOf(false) }
    SfListRow(tr("Country for \"Where to watch\""), { picking = true }, trailing = WhereToWatch.countryName(WhereToWatch.country))
    if (picking) CountryDialog { picking = false }
}

@Composable
private fun CountryDialog(onDismiss: () -> Unit) {
    val tv = isTv()
    val chosen = Settings.values.streamingCountry
    val countries = remember { WhereToWatch.countries.map { it to WhereToWatch.countryName(it) }.sortedWith(compareBy(java.text.Collator.getInstance()) { it.second }) }
    val first = remember { FocusRequester() }
    val selected = countries.indexOfFirst { it.first == chosen }
    val pick: (String) -> Unit = { code -> Settings.update { it.copy(streamingCountry = code) }; onDismiss() }
    SfDialog(tr("Country"), onDismiss, subtitle = tr("Where to watch")) {
        LazyColumn(if (tv) Modifier.fillMaxSize() else Modifier.heightIn(max = 420.dp), state = rememberLazyListState((selected + 1).coerceAtLeast(0))) {
            item(key = "auto") {
                SfListRow(tr("Automatic"), { pick("") }, detail = WhereToWatch.countryName(WhereToWatch.automatic), selected = chosen.isEmpty(),
                    focusRequester = first.takeIf { selected < 0 })
            }
            items(countries, key = { it.first }) { (code, name) ->
                SfListRow(name, { pick(code) }, selected = code == chosen, focusRequester = first.takeIf { code == chosen })
            }
        }
        if (tv) InitialFocus(first, always = true)
    }
}

private fun tvSearch(context: Context, title: String): Intent? =
    Intent(SearchManager.INTENT_ACTION_GLOBAL_SEARCH).putExtra(SearchManager.QUERY, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .takeIf { it.resolveActivity(context.packageManager) != null }

private fun start(context: Context, intent: Intent?): Boolean =
    intent != null && runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

private fun view(context: Context, url: String, app: String? = null): Boolean =
    start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app))

/**
 * Opens the service's app. A phone app gets the title where it takes the service's search address. TV apps are only
 * started: they don't document what they take, and some show an error for an address they don't know.
 * Without the app: the service's website on a phone, the app's store page on a TV.
 */
private fun openService(context: Context, offer: WatchOffer, title: String, country: String, page: String?) {
    val app: StreamingApp? = offer.app
    val pm = context.packageManager
    val tv = ServerSync.isTvDevice
    if (app == null) {
        if (page == null || tv || !view(context, page)) Toast.makeText(context, tr("Open %s yourself and search for the title", offer.name), Toast.LENGTH_LONG).show()
        return
    }
    val link = app.link(title, country, Locale.getDefault().language)
    for (name in if (tv) app.tvPackages + app.packages else app.packages) {
        val launch = pm.getLeanbackLaunchIntentForPackage(name).takeIf { tv } ?: pm.getLaunchIntentForPackage(name) ?: continue
        if (!tv && view(context, link, name)) return
        if (start(context, launch)) return
    }
    if (!tv && view(context, link)) return
    Toast.makeText(context, tr("%s isn't installed", offer.name), Toast.LENGTH_LONG).show()
    if (tv) view(context, "market://details?id=" + (app.tvPackages + app.packages).first())
}
