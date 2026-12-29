package com.mohamedt.streamforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.mohamedt.streamforge.core.tr

/**
 * The Trailer button's own full-screen player. Touch: tap to pause. Remote: OK pauses, Back closes.
 * YouTube can refuse single videos in embedded players, so there is a way over to YouTube ([onYouTube]).
 */
@Composable
fun TrailerDialog(title: String, keys: List<String>, imdbId: String?, onYouTube: (() -> Unit)?, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val trailer = rememberTrailerController()
        val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val front = state.isAtLeast(Lifecycle.State.RESUMED)
        LaunchedEffect(front) {
            if (!front) { trailer.updateActive(false); return@LaunchedEffect }
            trailer.updateKeys(keys, imdbId)
            trailer.playManually()
            trailer.updateActive(true)
        }
        TrailerPage(title, trailer, onYouTube, onDismiss)
    }
}

@Composable
internal fun TrailerPage(title: String, trailer: TrailerController, onYouTube: (() -> Unit)?, onDismiss: () -> Unit) {
    val tv = isTv()
    val phase = trailer.phase
    val focus = remember { FocusRequester() }
    val button = remember { FocusRequester() }
    val toggle = { if (phase == TrailerController.Phase.ENDED) trailer.replay() else trailer.togglePause() }
    if (tv && phase != TrailerController.Phase.UNAVAILABLE) InitialFocus(focus, always = true)
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .then(if (tv) Modifier.focusRequester(focus).onKeyEvent { e ->
                val hit = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.MediaPlayPause
                if (hit && phase != TrailerController.Phase.UNAVAILABLE) {
                    if (e.type == KeyEventType.KeyUp) toggle()
                    true
                } else false
            }.focusable(phase != TrailerController.Phase.UNAVAILABLE) else Modifier.clickable(interactionSource = null, indication = null, onClickLabel = tr("Pause"), onClick = toggle)),
        contentAlignment = Alignment.Center,
    ) {
        TrailerSurface(trailer, Modifier.fillMaxSize(), fit = true)
        when (phase) {
            TrailerController.Phase.IDLE, TrailerController.Phase.LOADING -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp)
                Text(tr("Loading trailer…"), fontSize = if (tv) 18.sp else 14.sp, color = Color.White.copy(alpha = 0.8f))
            }
            TrailerController.Phase.UNAVAILABLE -> Column(Modifier.widthIn(max = 420.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Text(tr("This trailer can't play inside StreamForge right now."), fontSize = if (tv) 20.sp else 16.sp, textAlign = TextAlign.Center, color = Color.White)
                if (tv) InitialFocus(button, always = true)
                if (onYouTube != null) SfButton("Watch on YouTube", onYouTube, kind = ButtonKind.PRIMARY, focusRequester = if (tv) button else null)
                else if (tv) SfButton("Close", onDismiss, focusRequester = button)
            }
            TrailerController.Phase.PLAYING -> if (trailer.paused) PlayGlyph(if (tv) 88.dp else 68.dp)
            TrailerController.Phase.ENDED -> if (tv) PlayGlyph(88.dp) else SfButton("Replay", { trailer.replay() }, icon = Icons.Filled.Replay)
        }
        if (!tv) Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassButton(Icons.Filled.Close, "Close", onDismiss)
            Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), style = display(17.sp), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (phase == TrailerController.Phase.PLAYING) {
                GlassButton(if (trailer.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    if (trailer.muted) "Unmute trailer" else "Mute trailer", { trailer.toggleMute() })
            }
        }
        if (tv && (trailer.paused || phase == TrailerController.Phase.LOADING || phase == TrailerController.Phase.ENDED)) {
            Text(title, Modifier.align(Alignment.BottomStart).padding(horizontal = Dims.gutter(), vertical = Dims.overscanY + 12.dp), style = display(30.sp), color = Color.White)
        }
    }
}
