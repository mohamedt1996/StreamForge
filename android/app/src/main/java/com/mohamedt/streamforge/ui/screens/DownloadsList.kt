package com.mohamedt.streamforge.ui.screens

import com.mohamedt.streamforge.core.tr
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.core.byteText
import com.mohamedt.streamforge.library.Download
import com.mohamedt.streamforge.library.Downloads
import com.mohamedt.streamforge.library.KidsFilter
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.ui.Artwork
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.ProgressLine
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.card

/** "Download", "42%", "Waiting", "Failed" or "Downloaded". */
internal fun downloadLabel(d: Download?): String {
    if (d == null) return "Download"
    if (d.path != null) return "Downloaded"
    val s = Downloads.states[d.key] ?: return "Waiting"
    return when {
        s.error != null -> "Failed"
        s.waiting && s.bytes <= 0 -> "Waiting"
        s.total > 0 -> "${(s.fraction * 100).toInt()}%"
        else -> s.bytes.byteText()
    }
}

/** Downloaded and downloading titles, on top of the Activity page. */
internal fun LazyListScope.downloadsSection() {
    // A kids profile sees family titles only, whoever downloaded them.
    val list = Downloads.all.filter { d -> !Profiles.kidsMode || d.item.genres.any { KidsFilter.genre(it) } }.sortedByDescending { it.addedAt }
    if (list.isEmpty()) return
    item(key = "downloads-title") {
        PageTitle("Downloads")
        Text("${list.count { it.path != null }} ready · ${list.sumOf { it.size }.byteText()}", color = Palette.secondary, fontSize = 14.sp)
    }
    items(list, key = { "dl-" + it.key }) { DownloadRow(it) }
    item(key = "downloads-space") { Spacer(Modifier.height(12.dp)) }
}

@Composable
private fun DownloadRow(d: Download) {
    val context = LocalContext.current
    var options by remember { mutableStateOf(false) }
    val state = Downloads.states[d.key]
    Row(
        Modifier.fillMaxWidth().card({
            val source = Downloads.source(d.item, d.episode)
            if (source != null) Player.play(context, PlaybackRequest(d.item, d.episode, source)) else options = true
        }, { options = true }, RoundedCornerShape(14.dp)).background(Palette.surface).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(d.item.poster, Modifier.width(48.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)), label = d.item.title.take(1))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(d.item.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            d.episode?.let { Text("${it.code} · ${it.title}", fontSize = 13.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (d.path != null) {
                val left = Library.progress(d.item, d.episode)?.takeIf { !it.finished }?.remainingText
                Text(listOfNotNull(d.size.byteText(), left, if (Library.isWatched(d.item, d.episode)) "Watched" else null).joinToString(" · "),
                    fontSize = 12.sp, color = Palette.secondary)
            } else {
                Text(state?.error ?: listOfNotNull(downloadLabel(d), state?.total?.takeIf { it > 0 }?.byteText()).joinToString(" of "),
                    fontSize = 12.sp, color = if (state?.error != null) Palette.live else Palette.secondary)
                if (state != null && state.error == null) { Spacer(Modifier.height(6.dp)); ProgressLine(state.fraction) }
            }
        }
        TextButton(onClick = { options = true }) { Text(if (d.path != null) "Remove" else "Options") }
    }
    if (options) DownloadDialog(d) { options = false }
}

@Composable
internal fun DownloadDialog(d: Download, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val failed = Downloads.states[d.key]?.error != null
    SfDialog(listOfNotNull(d.item.title, d.episode?.code).joinToString(" · "), onDismiss, actions = {
        if (failed) TextButton(onClick = {
            onDismiss()
            Downloads.retry(context, d)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }) { Text(tr("Try again")) }
        TextButton(onClick = { onDismiss(); Downloads.remove(context, d) }) {
            Text(if (d.path != null) "Delete" else "Cancel download", color = Palette.live)
        }
    }) {
        Text(if (d.path != null) "Delete the downloaded file from this device?" else Downloads.states[d.key]?.error ?: "Downloading in the background.")
    }
}
