package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.tr
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.GuideRepo
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.player.Multiview
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.Perf
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.SfTextField
import com.mohamedt.streamforge.ui.StreamForgeTheme
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.isTv

/** Up to four live channels at once; one of them has the sound. */
class MultiviewActivity : ComponentActivity() {
    private lateinit var model: Multiview
    private lateinit var audio: AudioManager
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> model.silence(false)
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> model.silence(true)
            }
        }
        .build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        audio = getSystemService(AudioManager::class.java)
        // Chromecast-class devices can't decode more than two streams at once.
        model = Multiview(this, limit = if (Perf.lowEnd(this)) 2 else 4)
        val first = savedInstanceState?.getLongArray(CHANNELS) ?: intent.getLongArrayExtra(CHANNELS) ?: LongArray(0)
        first.toList().mapNotNull { DispatcharrRepo.channel(it) }.forEach { model.add(it) }
        setContent {
            StreamForgeTheme {
                com.mohamedt.streamforge.ui.LeftToRight {
                    MultiviewScreen(model, onFullScreen = { ch ->
                        finish()
                        Player.playChannel(this, ch, DispatcharrRepo.channels)
                    }, onClose = { finish() })
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray(CHANNELS, model.tiles.map { it.channel.id }.toLongArray())
    }

    override fun onStart() {
        super.onStart()
        audio.requestAudioFocus(focusRequest)
        model.silence(false)
        model.resume()
    }

    override fun onStop() {
        super.onStop()
        model.pause()
        audio.abandonAudioFocusRequest(focusRequest)
    }

    override fun onDestroy() {
        model.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNELS = "channels"

        fun open(context: Context, channels: List<Channel> = emptyList()) {
            context.startActivity(Intent(context, MultiviewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(CHANNELS, channels.map { it.id }.toLongArray()))
        }
    }
}

/** What the channel list is open for: a new tile, or another channel in an existing one. */
private class Picking(val replace: Multiview.Tile?)

@Composable
private fun MultiviewScreen(model: Multiview, onFullScreen: (Channel) -> Unit, onClose: () -> Unit) {
    val tv = isTv()
    var picking by remember { mutableStateOf(if (model.tiles.isEmpty()) Picking(null) else null) }
    var menu by remember { mutableStateOf<Multiview.Tile?>(null) }
    val first = remember { FocusRequester() }
    val gap = if (tv) 10.dp else 4.dp

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).padding(if (tv) 24.dp else 0.dp)) {
        val cells = model.tiles.size + if (model.canAdd) 1 else 0
        val wide = maxWidth >= maxHeight
        val columns = if (cells <= 1) 1 else if (cells == 2) (if (wide) 2 else 1) else 2
        val rows = (cells + columns - 1) / columns.coerceAtLeast(1)
        val w: Dp = (maxWidth - gap * (columns - 1)) / columns
        val h: Dp = (maxHeight - gap * (rows - 1).coerceAtLeast(0)) / rows.coerceAtLeast(1)
        fun place(i: Int) = Modifier.offset((w + gap) * (i % columns), (h + gap) * (i / columns)).size(w, h)

        // Tiles are placed rather than nested in rows, so a changed layout keeps their surfaces.
        model.tiles.forEachIndexed { i, tile ->
            key(tile.id) {
                TileView(tile, active = model.active === tile, modifier = place(i), requester = if (i == 0) first else null,
                    onFocus = { if (tv) model.listen(tile) }) {
                    if (model.active === tile) menu = tile else model.listen(tile)
                }
            }
        }
        if (model.canAdd) key("add") {
            Box(place(model.tiles.size).card({ picking = Picking(null) }, shape = RoundedCornerShape(12.dp), focusScale = 1f, glow = false,
                focusRequester = if (model.tiles.isEmpty()) first else null).background(Palette.surface), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Filled.Add, null)
                    Text(tr("Add a channel"), fontWeight = FontWeight.SemiBold, fontSize = if (tv) 19.sp else 15.sp)
                }
            }
        }
    }
    if (picking == null && menu == null) InitialFocus(first, key = model.tiles.isEmpty())

    menu?.let { tile ->
        val top = remember { FocusRequester() }
        SfDialog(tile.channel.name, { menu = null }, subtitle = GuideRepo.now(tile.channel)?.title) {
            SfListRow(tr("Full screen"), { menu = null; onFullScreen(tile.channel) }, focusRequester = top)
            SfListRow(tr("Change channel"), { menu = null; picking = Picking(tile) })
            if (tile.failed) SfListRow(tr("Try again"), { menu = null; tile.load() })
            SfListRow(tr("Remove"), { menu = null; model.remove(tile) })
            SfListRow(tr("Close multiview"), onClose)
            InitialFocus(top, always = true)
        }
    }
    picking?.let { p ->
        ChannelPicker(exclude = model.tiles.map { it.channel.id }, onDismiss = { picking = null; if (model.tiles.isEmpty()) onClose() }) { ch ->
            picking = null
            if (p.replace != null) p.replace.show(ch) else model.add(ch)
        }
    }
}

@Composable
private fun TileView(tile: Multiview.Tile, active: Boolean, modifier: Modifier, requester: FocusRequester?, onFocus: () -> Unit, onClick: () -> Unit) {
    val tv = isTv()
    Box(modifier.card(onClick, shape = RoundedCornerShape(if (tv) 12.dp else 0.dp), focusScale = 1f, glow = false, focusRequester = requester,
        onFocus = { if (it) onFocus() })
        .border(if (active) 2.dp else 0.dp, if (active) Palette.accent else Color.Transparent, RoundedCornerShape(if (tv) 12.dp else 0.dp))) {
        AndroidView(factory = { context ->
            SurfaceView(context).apply {
                isFocusable = false
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = tile.mpv.attach(holder.surface)
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = tile.mpv.setSurfaceSize(width, height)
                    override fun surfaceDestroyed(holder: SurfaceHolder) = tile.mpv.detach()
                })
            }
        }, modifier = Modifier.fillMaxSize().padding(2.dp))
        if (tile.failed) Text(tr("This channel isn't responding"), modifier = Modifier.align(Alignment.Center).padding(12.dp), color = Palette.secondary)
        else if (tile.buffering) CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), color = Color.White)
        Row(Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.6f))
            .padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (active) Icon(Icons.AutoMirrored.Filled.VolumeUp, "Sound", modifier = Modifier.size(16.dp))
            Text(tile.channel.name, fontSize = if (tv) 15.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ChannelPicker(exclude: List<Long>, onDismiss: () -> Unit, onPick: (Channel) -> Unit) {
    val tv = isTv()
    var query by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    val all = DispatcharrRepo.channels
    val list = remember(query, all) {
        val q = query.trim()
        val favorites = Library.favoriteChannels.toSet()
        all.filter { it.id !in exclude && (q.isEmpty() || it.name.contains(q, ignoreCase = true) || it.number?.toString() == q) }
            .sortedByDescending { it.id in favorites }
    }
    SfDialog(tr("Choose a channel"), onDismiss) {
        SfTextField(query, { query = it }, "Filter channels")
        LazyColumn(Modifier.fillMaxWidth().then(if (tv) Modifier.weight(1f) else Modifier.height(380.dp)).padding(top = 10.dp)) {
            items(list, key = { it.id }) { ch ->
                SfListRow(ch.name, { onPick(ch) }, detail = GuideRepo.now(ch)?.title, trailing = if (Library.isFavoriteChannel(ch.id)) "★" else null,
                    focusRequester = if (ch.id == list.firstOrNull()?.id) first else null)
            }
        }
        InitialFocus(first, always = true)
    }
}
