package com.mohamedt.streamforge.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.ui.hairline
import kotlinx.coroutines.delay

/** When a picture of the place you are seeking to may be fetched. It takes a second connection to the same file. */
object SeekPreviews {
    const val OFF = "off"
    const val AUTO = "auto"
    const val ALL = "all"

    /** Seconds already loaded ahead that a torrent needs, so a picture can't make the film wait. */
    private const val AHEAD = 30

    enum class From { FILE, LINK, TORRENT, SERVER }

    fun from(source: PlaybackSource): From = when (val k = source.kind) {
        is SourceKind.Torrent -> From.TORRENT
        is SourceKind.Direct -> when {
            !k.url.startsWith("http") -> From.FILE
            source.id.startsWith("server:") || source.id.startsWith("xc-") -> From.SERVER
            else -> From.LINK
        }
        else -> From.SERVER
    }

    /** Own servers often allow one connection only, so they are left out unless asked for. */
    fun allowed(mode: String, from: From, aheadSeconds: Long): Boolean = when {
        mode == OFF -> false
        from == From.FILE || mode == ALL -> true
        from == From.TORRENT -> aheadSeconds >= AHEAD
        else -> from == From.LINK
    }
}

/** A second, silent player that only ever shows one still picture. */
private class PreviewPlayer(context: Context, private val url: String, private val headers: Map<String, String>) : MpvListener {
    private val mpv = Mpv(context, this, preview = true)
    private var loaded = false
    private var seeking = false
    private var wanted: Long? = null
    /** The place on screen, in ms; null before the first picture. */
    var shown by mutableStateOf<Long?>(null); private set
    private var target = 0L

    fun attach(surface: Surface, w: Int, h: Int) {
        mpv.attach(surface)
        mpv.setSurfaceSize(w, h)
        if (!loaded) { loaded = true; seeking = true; target = wanted ?: 0; wanted = null; mpv.load(url, target / 1000.0, headers) }
    }
    fun resize(w: Int, h: Int) = mpv.setSurfaceSize(w, h)
    fun detach() = mpv.detach()

    fun show(ms: Long) {
        // One at a time: the newest wish waits for the picture that is on its way.
        if (!loaded || seeking) { wanted = ms; return }
        if (ms == target && shown != null) return
        seeking = true
        target = ms
        mpv.command("seek", "%.3f".format(java.util.Locale.US, ms / 1000.0), "absolute+keyframes")
    }

    override fun onProperty(name: String, value: Any?) {}
    override fun onEvent(id: Int) {
        if (id != Mpv.EVENT_PLAYBACK_RESTART) return
        seeking = false
        shown = target
        wanted?.let { wanted = null; show(it) }
    }

    fun destroy() = mpv.destroy()
}

/**
 * The picture at [target] (ms) while seeking, null when not. Keeps its player for a while after a seek, so
 * the next one is quick. [visible] is told whether there is a picture, for making room for it.
 */
@Composable
internal fun SeekPicture(c: PlayerController, target: Long?, width: Dp, modifier: Modifier = Modifier, visible: (Boolean) -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    val url = c.playingUrl
    var player by remember(url) { mutableStateOf<PreviewPlayer?>(null) }
    LaunchedEffect(url, target != null) {
        if (target == null) {
            visible(false)
            delay(15_000)
            player = null
        } else if (player == null && url != null && !c.isLive && !c.casting && c.durationMs > 60_000) {
            // To the end counts as enough.
            val ahead = if (c.cachedMs >= c.durationMs - 5_000) Long.MAX_VALUE else (c.cachedMs - c.positionMs) / 1000
            if (SeekPreviews.allowed(Settings.values.seekPreviews, SeekPreviews.from(c.request.source), ahead))
                player = runCatching { PreviewPlayer(context, url, c.playingHeaders) }.getOrNull()
        }
    }
    val p = player ?: return
    DisposableEffect(p) { onDispose { p.destroy() } }
    LaunchedEffect(p, target) {
        if (target == null) return@LaunchedEffect
        delay(90)
        p.show(target)
    }
    val seen = target != null && p.shown != null
    LaunchedEffect(seen) { visible(seen) }
    val shape = RoundedCornerShape(12.dp)
    // Never fully clear: the view underneath is only set up once it is drawn.
    Box(modifier.size(width, width * 9f / 16f).alpha(if (seen) 1f else 0.01f).clip(shape).background(Color.Black).hairline(shape)) {
        AndroidView(factory = { ctx ->
            TextureView(ctx).apply {
                isFocusable = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surface = Surface(st).also { p.attach(it, w, h) } }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = p.resize(w, h)
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { p.detach(); surface?.release(); surface = null; return true }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        }, modifier = Modifier.fillMaxSize())
    }
}
