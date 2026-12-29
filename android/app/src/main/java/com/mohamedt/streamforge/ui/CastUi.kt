package com.mohamedt.streamforge.ui

import com.mohamedt.streamforge.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.cast.Cast
import com.mohamedt.streamforge.player.PlayerController

/** Chromecasts on the network. Once one plays, [onCast] closes the player on the phone. */
@Composable
fun CastDialog(c: PlayerController, onDismiss: () -> Unit, onCast: () -> Unit) {
    val obstacle = Cast.obstacle(c.playingUrl, c.playingHeaders)
    DisposableEffect(Unit) {
        Cast.scan(true)
        onDispose { Cast.scan(false) }
    }
    LaunchedEffect(Cast.title, Cast.connecting) { if (Cast.title != null && !Cast.connecting && Cast.device != null && c.casting) onCast() }
    SfDialog(tr("Play on"), onDismiss) {
        when {
            obstacle != null -> Text(obstacle, color = Palette.secondary)
            Cast.connecting -> Text(tr("Connecting…"), color = Palette.secondary)
            else -> {
                Cast.error?.let { Text(it, modifier = Modifier.padding(bottom = 8.dp)) }
                if (Cast.devices.isEmpty()) Text(tr("Looking for Chromecasts on your Wi-Fi…"), color = Palette.secondary)
                Cast.devices.forEach { d ->
                    SfListRow(d.name, {
                        c.casting = true
                        c.setPausedByUser(true)
                        Cast.play(d, c.request, c.playingUrl.orEmpty(), c.positionMs)
                    })
                }
            }
        }
    }
}

/** What the Chromecast plays, with its controls, above the tab bar. */
@Composable
fun CastBar() {
    val title = Cast.title ?: return
    Column(Modifier.fillMaxWidth().background(Palette.raised)) {
        ProgressLine(if (Cast.durationMs > 0) Cast.positionMs.toFloat() / Cast.durationMs else 0f)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr("Playing on %s", Cast.device ?: "Chromecast"), fontSize = 12.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ Cast.seekBy(-10_000) }) { Icon(Icons.Filled.Replay10, "Back 10 seconds") }
            IconButton({ Cast.togglePause() }) { Icon(if (Cast.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (Cast.paused) "Play" else "Pause") }
            IconButton({ Cast.seekBy(30_000) }) { Icon(Icons.Filled.Forward30, "Forward 30 seconds") }
            IconButton({ Cast.stop() }) { Icon(Icons.Filled.Close, "Stop casting") }
        }
    }
}
