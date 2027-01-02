package com.mohamedt.streamforge

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.ui.Artwork
import com.mohamedt.streamforge.ui.ButtonKind
import com.mohamedt.streamforge.ui.Chip
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.DeviceInput
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.SfButton
import com.mohamedt.streamforge.ui.StreamForgeTheme
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.display
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isTv
import com.mohamedt.streamforge.ui.withText
import com.mohamedt.streamforge.youtube.YouTubeFollow
import com.mohamedt.streamforge.youtube.YouTubeInfo
import com.mohamedt.streamforge.youtube.YouTubeLink
import com.mohamedt.streamforge.youtube.YouTubePlayer
import kotlinx.coroutines.launch

/**
 * One followed YouTube channel: YouTube's player, and the channel's videos and live streams next to it (below it
 * on a phone). On a TV, choosing a video fills the screen with the player, and the remote works it.
 */
class YouTubeActivity : ComponentActivity() {
    private lateinit var player: YouTubePlayer
    private var big by mutableStateOf(false)
    private var covering: View? = null
    private var coveringDone: WebChromeClient.CustomViewCallback? = null
    private val leaveFullScreen = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { coveringDone?.onCustomViewHidden(); cover(null, null) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(ID)?.takeIf(YouTubeLink::isId) ?: return finish()
        val follow = YouTubeFollow(id, intent.getStringExtra(NAME) ?: "")
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val tv = DeviceInput.isTv(this)
        player = YouTubePlayer(this, tv)
        player.onFullScreen = ::cover
        player.onEnd = { big = false }
        player.open(follow)
        onBackPressedDispatcher.addCallback(this, leaveFullScreen)
        lifecycleScope.launch {
            snapshotFlow { player.playing }.collect {
                if (it) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        setContent { StreamForgeTheme { YouTubePage(follow, player, big, onPlay = { player.play(it); big = tv }, onBig = { big = true }) } }
    }

    /** The full screen button of YouTube's player, on phones and tablets. */
    private fun cover(view: View?, done: WebChromeClient.CustomViewCallback?) {
        val root = window.decorView as FrameLayout
        covering?.let { root.removeView(it) }
        covering = view
        coveringDone = done
        leaveFullScreen.isEnabled = view != null
        val bars = WindowInsetsControllerCompat(window, root)
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
            view.setBackgroundColor(android.graphics.Color.BLACK)
            root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::player.isInitialized) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { if (down && event.repeatCount == 0) player.toggle(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (down) player.resume(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> { if (down) player.pause(); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (down) player.next(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (down) player.previous(); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) player.seek(Settings.values.seekStep); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) player.seek(-Settings.values.seekStep); return true }
        }
        if (!big) return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> if (!down) { if (player.onButtons) player.leaveButtons() else big = false }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                if (down && event.repeatCount == 0) { if (player.onButtons) player.pressButton() else player.toggle() }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) { if (player.onButtons) player.step(false) else player.seek(-Settings.values.seekStep) }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) { if (player.onButtons) player.step(true) else player.seek(Settings.values.seekStep) }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
                if (down) { if (player.onButtons) player.step(event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) else if (event.repeatCount == 0) player.enterButtons() }
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    override fun onStart() {
        super.onStart()
        if (::player.isInitialized) player.onStart()
    }

    // YouTube's rules: nothing plays that can't be seen.
    override fun onStop() {
        super.onStop()
        if (::player.isInitialized) player.onStop()
    }

    override fun onDestroy() {
        cover(null, null)
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    companion object {
        private const val ID = "id"
        private const val NAME = "name"

        fun open(context: Context, follow: YouTubeFollow) {
            context.startActivity(Intent(context, YouTubeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(ID, follow.id).putExtra(NAME, follow.name))
        }
    }
}

@Composable
private fun YouTubePage(follow: YouTubeFollow, player: YouTubePlayer, big: Boolean, onPlay: (Int) -> Unit, onBig: () -> Unit) {
    val tv = isTv()
    val first = remember { FocusRequester() }
    val videos = player.videos
    LaunchedEffect(follow.id) { YouTubeInfo.load(follow.id) }
    val rows = rememberLazyListState()
    // Out of the full screen: back on the video that is in the player, which may be further down by now.
    LaunchedEffect(big) { if (tv && !big && player.current >= 0) rows.scrollToItem(player.current) }
    InitialFocus(first, key = videos?.isNotEmpty() to big, enabled = !big, always = true)
    val edge = if (tv) Modifier.padding(horizontal = Dims.gutter(), vertical = Dims.overscanY) else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)

    Box(Modifier.fillMaxSize().background(if (big) Color.Black else Palette.background)) {
        BoxWithConstraints(Modifier.fillMaxSize().then(if (big) Modifier else edge)) {
            val wide = maxWidth > maxHeight
            val gap = if (tv) 24.dp else if (wide) 16.dp else 0.dp
            val width = if (big || !wide) maxWidth else minOf(maxWidth * (if (tv) 0.56f else 0.62f), maxHeight * 0.78f * 16f / 9f)
            val height = if (big) maxHeight else width * 9f / 16f
            // The player is placed, not nested: it stays the same view when the page is turned or filled.
            Box(Modifier.size(width, height).background(Color.Black), contentAlignment = Alignment.Center) {
                val web = player.web
                if (web != null && !player.unreachable) {
                    AndroidView(factory = { context -> FrameLayout(context) }, modifier = Modifier.fillMaxSize(), update = { frame ->
                        if (web.parent !== frame) {
                            (web.parent as? ViewGroup)?.removeView(web)
                            frame.removeAllViews()
                            frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                        }
                    })
                } else {
                    Text(tr("YouTube didn't load. Check the internet connection, then open this page again."), Modifier.padding(24.dp),
                        color = Palette.secondary, fontSize = if (tv) 17.sp else 14.sp, textAlign = TextAlign.Center)
                }
            }
            if (!big) {
                if (wide) {
                    Column(Modifier.offset(y = height + 14.dp).width(width)) { About(follow, player, onBig) }
                    Videos(follow, player, rows, first, onPlay, Modifier.offset(x = width + gap).width(maxWidth - width - gap), null)
                } else {
                    Videos(follow, player, rows, first, onPlay, Modifier.padding(top = height)) {
                        Column(Modifier.padding(top = 14.dp, bottom = 4.dp)) { About(follow, player, onBig) }
                    }
                }
            }
        }
    }
}

/** Under the player: whose videos these are, following it, and the way to YouTube itself. */
@Composable
private fun About(follow: YouTubeFollow, player: YouTubePlayer, onBig: () -> Unit) {
    val tv = isTv()
    val context = androidx.compose.ui.platform.LocalContext.current
    val info = YouTubeInfo.of(follow.id)
    val name = (if (follow.kind == YouTubeFollow.Kind.CHANNEL) info?.author else info?.title)?.ifEmpty { null } ?: follow.name
    Text(name, style = display(if (tv) 24.sp else 21.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (follow.kind != YouTubeFollow.Kind.CHANNEL && !info?.author.isNullOrEmpty()) Text(info!!.author, color = Palette.secondary, fontSize = if (tv) 15.sp else 13.sp)
    Spacer(Modifier.height(10.dp))
    val followed = Library.youtube.any { it.id == follow.id }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        SfButton(if (followed) "Unfollow" else "Follow", { Library.followYouTube(follow.copy(name = name), !followed) },
            icon = if (followed) Icons.Filled.PersonRemove else Icons.Filled.PersonAdd)
        SfButton("YouTube", { YouTubePlayer.openOutside(context, Uri.parse(currentPage(follow, player))) }, icon = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = "Open in YouTube")
        if (tv && player.current >= 0) SfButton(null, onBig, icon = Icons.Filled.Fullscreen, kind = ButtonKind.PRIMARY, contentDescription = "Full screen")
    }
    if (tv) {
        Spacer(Modifier.height(10.dp))
        Text(tr("Full screen: OK pauses, left and right skip, up reaches YouTube's own buttons."), fontSize = 14.sp, lineHeight = 19.sp, color = Palette.tertiary)
    }
}

/** What is in the player, or the channel's page before something is. */
private fun currentPage(follow: YouTubeFollow, player: YouTubePlayer): String =
    player.videos?.getOrNull(player.current)?.let { YouTubeFollow(it).page } ?: follow.page

@Composable
private fun Videos(follow: YouTubeFollow, player: YouTubePlayer, rows: LazyListState, first: FocusRequester, onPlay: (Int) -> Unit, modifier: Modifier, top: (@Composable () -> Unit)?) {
    val tv = isTv()
    val videos = player.videos
    val live = player.list == follow.liveList && follow.liveList != null
    LazyColumn(modifier.fillMaxSize(), rows, contentPadding = PaddingValues(start = if (top != null) 16.dp else 4.dp, end = if (top != null) 16.dp else 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 8.dp)) {
        if (top != null) item(key = "top") { top() }
        follow.liveList?.let { liveList ->
            item(key = "lists") {
                Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Videos", !live) { player.show(follow.list!!) }
                    Chip("Live streams", live) { player.show(liveList) }
                }
            }
        }
        when {
            player.unreachable -> Unit
            videos == null -> item(key = "loading") { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), color = Color.White) } }
            videos.isEmpty() -> item(key = "none") {
                Text(tr(if (live) "This channel has no live streams." else "YouTube shows no videos here."), Modifier.padding(16.dp), color = Palette.secondary, fontSize = if (tv) 17.sp else 14.sp)
            }
            else -> itemsIndexed(videos, key = { i, id -> "$id/$i" }) { i, id ->
                VideoRow(id, i == player.current, if (i == maxOf(0, player.current)) first else null) { onPlay(i) }
            }
        }
    }
}

@Composable
private fun VideoRow(id: String, current: Boolean, requester: FocusRequester?, onClick: () -> Unit) {
    val tv = isTv()
    val info = YouTubeInfo.of(id)
    LaunchedEffect(id) { YouTubeInfo.load(id) }
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().card(onClick, shape = shape, focusScale = 1.02f, glow = false, focusRequester = requester)
        .background(if (current) Palette.surfaceHigh else Palette.surface).hairline(shape).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 128.dp, height = 72.dp).clip(RoundedCornerShape(8.dp))) { Artwork(YouTubeInfo.thumbnail(id), Modifier.fillMaxSize()) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).then(if (tv) Modifier.height(72.dp.withText()) else Modifier), verticalArrangement = Arrangement.Center) {
            Text(if (info?.elsewhere == true) tr("Its owner lets it play on YouTube only.") else info?.title?.ifEmpty { tr("YouTube video") } ?: "", fontSize = if (tv) 15.sp else 14.sp,
                lineHeight = if (tv) 20.sp else 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = if (info?.elsewhere == true) Palette.secondary else Color.White)
            if (current) Text(tr("In the player"), fontSize = 12.sp, color = Palette.accent, maxLines = 1)
        }
    }
}
