package com.mohamedt.streamforge.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.library.Release
import com.mohamedt.streamforge.library.ReleaseCalendar
import com.mohamedt.streamforge.library.ReleaseKind
import com.mohamedt.streamforge.metadata.Trakt
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.EmptyState
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Loading
import com.mohamedt.streamforge.ui.LocalNav
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.Pill
import com.mohamedt.streamforge.ui.PullRefresh
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isTv
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun CalendarScreen() {
    val nav = LocalNav.current
    val tv = isTv()
    val calendar = ReleaseCalendar
    var filter by rememberSaveable { mutableStateOf("All") }
    LaunchedEffect(Profiles.activeId, Library.favorites.size, Trakt.watchlist.size) { calendar.refresh() }
    val today = LocalDate.now()
    val shown = calendar.entries.filter { filter == "All" || (filter == "Series") == (it.kind == ReleaseKind.EPISODE) }
    val (out, coming) = shown.partition { it.day.isBefore(today) }
    val first = remember { FocusRequester() }
    InitialFocus(first, key = coming.isNotEmpty())

    val page = @Composable {
        when {
            calendar.entries.isEmpty() && calendar.loading -> Loading("Checking release dates…")
            calendar.entries.isEmpty() -> EmptyState("Nothing coming up yet", "Add series and movies to My List, or start watching a series. New episodes and releases then show here.",
                actionTitle = "Check again", icon = Icons.Filled.CalendarMonth) { calendar.refresh(force = true) }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = if (tv) Dims.overscanY else 10.dp, bottom = 60.dp)) {
                item(key = "top") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter()), verticalAlignment = Alignment.CenterVertically) {
                        PageTitle("Release calendar", Modifier.weight(1f))
                        if (calendar.loading) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
                    }
                    Row(Modifier.padding(horizontal = Dims.gutter(), vertical = if (tv) 14.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(if (tv) 12.dp else 8.dp)) {
                        listOf("All", "Series", "Movies").forEachIndexed { i, f -> Chip(f, filter == f, focusRequester = if (i == 0) first else null) { filter = f } }
                    }
                }
                coming.groupBy { it.day }.forEach { (day, list) ->
                    item(key = "d$day") { DayTitle(day, today) }
                    items(list, key = { it.key }) { r -> ReleaseRow(r) { nav.push(Screen.Detail(r.item)) } }
                }
                if (coming.isEmpty()) item(key = "none") {
                    Text(tr("Nothing coming up yet"), color = Palette.secondary, fontSize = if (tv) 18.sp else 15.sp, modifier = Modifier.padding(horizontal = Dims.gutter(), vertical = 10.dp))
                }
                if (out.isNotEmpty()) {
                    item(key = "out") { Heading(tr("Out in the last 7 days")) }
                    items(out.reversed(), key = { "o" + it.key }) { r -> ReleaseRow(r, date = r.day) { nav.push(Screen.Detail(r.item)) } }
                }
                if (calendar.incomplete) item(key = "incomplete") {
                    Text(tr("Some titles couldn't be checked. Open this page again later."), color = Palette.secondary, fontSize = if (tv) 16.sp else 13.sp,
                        modifier = Modifier.padding(horizontal = Dims.gutter(), vertical = 16.dp))
                }
            }
        }
    }
    if (tv) page() else PullRefresh({ calendar.refresh(force = true) }) { page() }
}

@Composable
private fun DayTitle(day: LocalDate, today: LocalDate) = Heading(when (day) {
    today -> tr("Today")
    today.plusDays(1) -> tr("Tomorrow")
    else -> dayText(day, today)
}, if (day <= today.plusDays(1)) dayText(day, today) else null)

private fun dayText(day: LocalDate, today: LocalDate): String {
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), if (day.year == today.year) "EEEEdMMMM" else "EEEEdMMMMy")
    return day.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}

@Composable
private fun Heading(text: String, detail: String? = null) {
    val tv = isTv()
    Row(Modifier.padding(start = Dims.gutter(), end = Dims.gutter(), top = if (tv) 18.dp else 16.dp, bottom = if (tv) 8.dp else 8.dp).semantics { heading() }, verticalAlignment = Alignment.Bottom) {
        Text(text, style = display(if (tv) 22.sp else 18.sp))
        if (detail != null) Text(detail, Modifier.padding(start = 10.dp, bottom = 1.dp), fontSize = if (tv) 16.sp else 13.sp, color = Palette.secondary)
    }
}

@Composable
private fun ReleaseRow(r: Release, date: LocalDate? = null, onClick: () -> Unit) {
    val tv = isTv()
    val shape = RoundedCornerShape(if (tv) 18.dp else 16.dp)
    val width = if (tv) 150.dp else 112.dp
    Row(
        Modifier.padding(horizontal = Dims.gutter(), vertical = if (tv) 6.dp else 5.dp).widthIn(max = 900.dp).fillMaxWidth()
            .card(onClick, shape = shape, focusScale = if (tv) 1.02f else null, glow = false).background(Palette.surface).hairline(shape).padding(if (tv) 12.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(width).height(width * 9 / 16).clip(RoundedCornerShape(10.dp)).background(Palette.surfaceHigh)) {
            AsyncImage(r.episode?.still ?: r.item.backdrop ?: r.item.poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Spacer(Modifier.width(if (tv) 18.dp else 12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(r.item.title, fontSize = if (tv) 19.sp else 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (r.kind) {
                ReleaseKind.EPISODE -> r.episode?.let { "${it.code} · ${it.title}" } ?: ""
                ReleaseKind.CINEMA -> tr("In cinemas")
                ReleaseKind.HOME -> tr("To stream or buy")
            }, fontSize = if (tv) 16.sp else 13.sp, color = Palette.secondary, maxLines = if (tv) 1 else 2, overflow = TextOverflow.Ellipsis)
            if (date != null) Text(dayText(date, LocalDate.now()), fontSize = if (tv) 15.sp else 12.sp, color = Palette.secondary)
        }
        if (r.opensSeason) { Spacer(Modifier.width(10.dp)); Pill(if (r.episode?.season == 1) "NEW SERIES" else "NEW SEASON", Palette.accent.copy(alpha = 0.45f)) }
    }
}
