package com.mohamedt.streamforge.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.library.FoundList
import com.mohamedt.streamforge.library.ListImport
import com.mohamedt.streamforge.library.ListTarget
import com.mohamedt.streamforge.metadata.Trakt
import com.mohamedt.streamforge.ui.screens.Section

/** In Settings: brings lists from Letterboxd, IMDb and Trakt into the library. */
@Composable
fun ImportSection() {
    val tv = isTv()
    val context = LocalContext.current
    val small = if (tv) 16.sp else 13.sp
    Column(Modifier.fillMaxWidth().widthIn(max = 900.dp)) {
        if (!tv) {
            val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) ListImport.open(context.applicationContext, it) }
            Section("From a file", "Letterboxd: Settings > Data > Export your data, then choose the ZIP here. IMDb: open your watchlist or ratings on the website, press Export, then choose the CSV.") {
                SfButton("Choose files", { files.launch(arrayOf("*/*")) }, icon = Icons.Filled.FolderOpen, enabled = !ListImport.running && !ListImport.loading)
            }
        }
        Section("From Trakt", if (tv) "Files from Letterboxd and IMDb are imported on a phone or tablet. With a sync server the titles then appear here too." else null) {
            if (Trakt.signedIn) SfButton("Show my Trakt lists", { ListImport.openTrakt() }, icon = Icons.Filled.Refresh, enabled = !ListImport.running && !ListImport.loading)
            else Text(tr("Sign in to Trakt first, in Settings > Artwork and Trakt."), fontSize = small, color = Palette.secondary)
        }
        ListImport.message?.let { Text(it, fontSize = small, color = Color(0xFFE9A23B), modifier = Modifier.padding(vertical = 8.dp)) }
        if (ListImport.running) Running() else {
            ListImport.lists.toList().forEach { ListRow(it) }
            val chosen = ListImport.lists.count { it.target != ListTarget.SKIP }
            if (chosen > 0) SfButton("Import", { ListImport.start() }, Modifier.padding(vertical = 12.dp), icon = Icons.Filled.Check, kind = ButtonKind.PRIMARY)
            ListImport.result?.let { Done(it) }
        }
    }
}

@Composable
private fun ListRow(l: FoundList) {
    val tv = isTv()
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).background(Palette.surface, shape).hairline(shape).padding(if (tv) 18.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text(if (l.name == "Watchlist" || l.name == "Watched") tr(l.name) else l.name, fontSize = if (tv) 18.sp else 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(l.source, l.count?.let { tr("%s titles", it) }).joinToString(" · "), fontSize = if (tv) 15.sp else 13.sp, color = Palette.secondary)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Watchlist", l.target == ListTarget.WATCHLIST) { ListImport.target(l, ListTarget.WATCHLIST) }
            Chip("Watched", l.target == ListTarget.WATCHED) { ListImport.target(l, ListTarget.WATCHED) }
            Chip("Skip list", l.target == ListTarget.SKIP) { ListImport.target(l, ListTarget.SKIP) }
        }
    }
}

@Composable
private fun Running() {
    Section("Importing", "You can leave this page. Keep StreamForge open until it is done.") {
        Text(if (ListImport.total == 0) tr("Reading the lists…") else tr("%s of %s titles", ListImport.done, ListImport.total))
        LinearProgressIndicator({ if (ListImport.total == 0) 0f else ListImport.done.toFloat() / ListImport.total }, Modifier.fillMaxWidth(), color = Palette.accent)
        SfButton("Stop", { ListImport.stop() })
    }
}

@Composable
private fun Done(r: ListImport.Result) {
    Section("Imported") {
        Text(tr("%s titles added", r.added), fontWeight = FontWeight.SemiBold)
        if (r.known > 0) Text(tr("%s were already there", r.known), color = Palette.secondary, fontSize = if (isTv()) 16.sp else 14.sp)
        if (r.missing.isNotEmpty()) {
            Text(tr("%s not found:", r.missing.size), color = Palette.secondary, fontSize = if (isTv()) 16.sp else 14.sp)
            Text(r.missing.take(40).joinToString("\n") { e -> e.title + (e.year?.let { " ($it)" } ?: "") } + if (r.missing.size > 40) "\n…" else "", fontSize = if (isTv()) 15.sp else 13.sp)
        }
    }
}
