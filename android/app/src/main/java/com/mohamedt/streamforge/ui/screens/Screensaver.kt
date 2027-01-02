package com.mohamedt.streamforge.ui.screens

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.view.KeyEvent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import coil3.compose.AsyncImage
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.forProfile
import com.mohamedt.streamforge.metadata.Trakt
import com.mohamedt.streamforge.ui.Navigator
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.StreamForgeTheme
import com.mohamedt.streamforge.ui.TitleArt
import com.mohamedt.streamforge.ui.isLowEnd
import kotlinx.coroutines.delay
import java.util.Date
import java.util.Locale

/** Artwork of the titles on this device, for the TV's screensaver and for when StreamForge itself is left open. */
object Artwork {
    fun titles(): List<MediaItem> {
        val own = Library.favorites + Library.continueWatching.map { it.item } + Trakt.watchlist + DispatcharrRepo.recentMovies.take(40) + DispatcharrRepo.recentSeries.take(40)
        val popular = HomeData.trendingMovies + HomeData.trendingSeries + HomeData.catalogs.flatMap { it.second }
        fun List<MediaItem>.usable() = forProfile().filter { !it.backdrop.isNullOrBlank() }.distinctBy { it.id }
        // The person's own titles come first; popular ones only fill up a short list.
        return own.usable().shuffled().let { if (it.size >= 12) it else (it + popular.usable().shuffled()).distinctBy { i -> i.id } }.take(60)
    }

    // MARK: While StreamForge is open

    private var lastInput by mutableLongStateOf(System.currentTimeMillis())
    var showing by mutableStateOf(false)
        private set
    private var current: MediaItem? = null
    private var opened by mutableStateOf<MediaItem?>(null)

    /** Every key press passes here first. True when it only ended the artwork, or opened the title on it. */
    fun input(event: KeyEvent): Boolean {
        lastInput = System.currentTimeMillis()
        if (!showing) return false
        if (event.action == KeyEvent.ACTION_UP) {
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) opened = current
            showing = false
        }
        return true
    }

    @Composable
    fun WhenIdle(nav: Navigator) {
        val minutes = Settings.values.tvArtworkMinutes
        val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
        LaunchedEffect(minutes, resumed) {
            // Coming back from the player isn't sitting idle.
            lastInput = System.currentTimeMillis()
            if (!resumed) showing = false
            while (minutes > 0 && resumed) {
                delay(5_000)
                if (!showing && System.currentTimeMillis() - lastInput >= minutes * 60_000L && titles().isNotEmpty()) showing = true
            }
        }
        LaunchedEffect(opened) { opened?.let { opened = null; nav.push(Screen.Detail(it)) } }
        if (showing) ArtworkShow(Modifier.fillMaxSize()) { current = it }
    }
}

@Composable
fun ArtworkShow(modifier: Modifier = Modifier, onTitle: (MediaItem) -> Unit = {}) {
    val titles = remember(DispatcharrRepo.recentMovies.size, HomeData.trendingMovies.size) { Artwork.titles() }
    var at by remember { mutableIntStateOf(0) }
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(titles) { while (true) { delay(14_000); at++ } }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(60_000 - System.currentTimeMillis() % 60_000) } }
    LaunchedEffect(at, titles) { titles.getOrNull(at % maxOf(1, titles.size))?.let(onTitle) }
    val still = isLowEnd()
    Box(modifier.background(Color.Black)) {
        Crossfade(at, animationSpec = tween(if (still) 700 else 1_600), label = "artwork") { i ->
            val item = titles.getOrNull(i % maxOf(1, titles.size)) ?: return@Crossfade
            // The text changes sides, so nothing stays on the same spot of the screen for long.
            val end = i % 2 == 1
            val zoom = remember { Animatable(1f) }
            LaunchedEffect(Unit) { if (!still) zoom.animateTo(1.08f, tween(17_000, easing = LinearEasing)) }
            Box(Modifier.fillMaxSize()) {
                AsyncImage(item.backdrop, null, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }, contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.3f to Color.Transparent, 0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f))))
                Column(Modifier.align(if (end) Alignment.TopEnd else Alignment.TopStart).padding(horizontal = 56.dp, vertical = 40.dp),
                    horizontalAlignment = if (end) Alignment.End else Alignment.Start) { Clock(now) }
                Column(Modifier.align(if (end) Alignment.BottomEnd else Alignment.BottomStart).padding(horizontal = 56.dp, vertical = 44.dp).widthIn(max = 460.dp),
                    horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
                    TitleArt(item.title, item.logo, 34.sp, 340.dp, 90.dp)
                    Spacer(Modifier.height(8.dp))
                    Text((listOf(tr(if (item.type == MediaType.SERIES) "Series" else "Movie")) + itemMeta(item)).joinToString("  ·  "), fontSize = 16.sp,
                        color = Color.White.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = if (end) TextAlign.End else TextAlign.Start)
                }
            }
        }
        if (titles.isEmpty()) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) { Clock(now) }
    }
}

@Composable
private fun Clock(now: Date) {
    val context = LocalContext.current
    Text(DateFormat.getTimeFormat(context).format(now), fontSize = 40.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
    Text(DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM"), now).toString(), fontSize = 17.sp, color = Color.White.copy(alpha = 0.78f))
}

/** The same as the TV's own screensaver, where the TV lets people choose one. */
class ArtworkDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        HomeData.refresh()
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@ArtworkDream)
            setViewTreeSavedStateRegistryOwner(this@ArtworkDream)
            setContent { StreamForgeTheme { ArtworkShow(Modifier.fillMaxSize()) } }
        }
        // Compose looks for these from the window's root.
        window.decorView.setViewTreeLifecycleOwner(this)
        window.decorView.setViewTreeSavedStateRegistryOwner(this)
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        showing = true
        registry.currentState = Lifecycle.State.RESUMED
    }

    override fun onDreamingStopped() {
        showing = false
        registry.currentState = Lifecycle.State.CREATED
        super.onDreamingStopped()
    }

    override fun onDestroy() {
        showing = false
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    companion object {
        /** The TV's screensaver is this app's. */
        var showing = false; private set

        /** Opens the TV's screensaver choice. False on TVs that don't have one (many with Google TV). */
        fun choose(context: Context): Boolean {
            val pages = listOf(
                Intent(android.provider.Settings.ACTION_DREAM_SETTINGS),
                Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.device.display.daydream.DaydreamActivity")),
            )
            return pages.any { page ->
                try {
                    context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: ActivityNotFoundException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
        }
    }
}
